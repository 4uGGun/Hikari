package main

import (
	"context"
	"errors"
	"net"
	"net/netip"
	"strconv"
	"sync"
	"sync/atomic"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/tun/netstack"
)

// resolver finds the addresses of hosts inside the tunnel. The DNS servers of the configuration are asked first;
// when they are silent (many «unblocking» DNS servers of WARP configurations answer only their own subscribers,
// not the WARP address the question comes from) public ones are asked as well, through the tunnel too. The
// resolver of netstack asks its servers one by one, 5 s each, twice: five silent servers made a name take 50 s.
type resolver struct {
	tnet            *netstack.Net
	primary, backup []netip.Addr
	hasV4, hasV6    bool
	mu              sync.Mutex
	cache           map[string]cachedAddrs
	// The public servers answered when those of the configuration did not: from then on both are asked at once.
	backupFirst atomic.Bool
}

type cachedAddrs struct {
	addrs []netip.Addr
	until time.Time
}

const (
	// How long the servers of the configuration have before the public ones are asked too.
	backupAfter = 1500 * time.Millisecond
	lookupLimit = 10 * time.Second
	cacheFor    = 5 * time.Minute
)

func newResolver(tnet *netstack.Net, local, servers []netip.Addr) *resolver {
	r := &resolver{tnet: tnet, cache: map[string]cachedAddrs{}}
	for _, a := range local {
		if a.Is4() {
			r.hasV4 = true
		} else {
			r.hasV6 = true
		}
	}
	usable := func(a netip.Addr) bool { return (a.Is4() && r.hasV4) || (a.Is6() && r.hasV6) }
	seen := map[netip.Addr]bool{}
	for _, s := range servers {
		if usable(s) && !seen[s] {
			seen[s] = true
			r.primary = append(r.primary, s)
		}
	}
	for _, s := range []string{"1.1.1.1", "8.8.8.8", "2606:4700:4700::1111"} {
		a := netip.MustParseAddr(s)
		if usable(a) && !seen[a] {
			seen[a] = true
			r.backup = append(r.backup, a)
		}
	}
	return r
}

// lookup gives the usable addresses of host, IPv4 first.
func (r *resolver) lookup(ctx context.Context, host string) ([]netip.Addr, error) {
	if a, err := netip.ParseAddr(host); err == nil {
		return []netip.Addr{a}, nil
	}
	r.mu.Lock()
	if c, ok := r.cache[host]; ok && time.Now().Before(c.until) {
		r.mu.Unlock()
		return c.addrs, nil
	}
	r.mu.Unlock()

	ctx, cancel := context.WithTimeout(ctx, lookupLimit)
	defer cancel()
	type answer struct {
		addrs  []netip.Addr
		err    error
		backup bool
	}
	answers := make(chan answer, len(r.primary)+len(r.backup))
	pending := 0
	ask := func(servers []netip.Addr, backup bool) {
		for _, s := range servers {
			pending++
			go func(server netip.Addr) {
				a, err := r.ask(ctx, server, host)
				answers <- answer{a, err, backup}
			}(s)
		}
	}
	backupAsked := false
	askBackup := func() {
		if !backupAsked {
			backupAsked = true
			ask(r.backup, true)
		}
	}
	ask(r.primary, false)
	if pending == 0 || r.backupFirst.Load() {
		askBackup()
	}
	timer := time.NewTimer(backupAfter)
	defer timer.Stop()
	var lastErr error = errors.New("нет DNS-серверов")
	for pending > 0 {
		select {
		case a := <-answers:
			pending--
			if a.err == nil && len(a.addrs) > 0 {
				if a.backup {
					r.backupFirst.Store(true)
				}
				r.mu.Lock()
				r.cache[host] = cachedAddrs{a.addrs, time.Now().Add(cacheFor)}
				r.mu.Unlock()
				return a.addrs, nil
			}
			if a.err != nil {
				lastErr = a.err
			}
			if pending == 0 {
				askBackup()
			}
		case <-timer.C:
			askBackup()
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
	return nil, lastErr
}

// ask puts the question to one server, by UDP (TCP when the answer is too long) through the tunnel.
func (r *resolver) ask(ctx context.Context, server netip.Addr, host string) ([]netip.Addr, error) {
	target := netip.AddrPortFrom(server, 53).String()
	res := &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			if network == "tcp" || network == "tcp4" || network == "tcp6" {
				return r.tnet.DialContext(ctx, "tcp", target)
			}
			return r.tnet.DialContext(ctx, "udp", target)
		},
	}
	found, err := res.LookupNetIP(ctx, "ip", host)
	if err != nil {
		return nil, err
	}
	var v4, v6 []netip.Addr
	for _, a := range found {
		a = a.Unmap()
		switch {
		case a.Is4() && r.hasV4:
			v4 = append(v4, a)
		case a.Is6() && r.hasV6:
			v6 = append(v6, a)
		}
	}
	return append(v4, v6...), nil
}

// dial connects to address («host:port») through the tunnel, trying the addresses of the host in turn.
func (r *resolver) dial(ctx context.Context, address string) (net.Conn, error) {
	host, portText, err := net.SplitHostPort(address)
	if err != nil {
		return nil, err
	}
	port, err := strconv.Atoi(portText)
	if err != nil || port <= 0 || port > 65535 {
		return nil, errors.New("неверный порт: " + portText)
	}
	addrs, err := r.lookup(ctx, host)
	if err != nil {
		return nil, err
	}
	var lastErr error
	for i, a := range addrs {
		// The last address gets the time that is left; the others a share of it.
		attempt := ctx
		var cancel context.CancelFunc = func() {}
		if deadline, ok := ctx.Deadline(); ok && i < len(addrs)-1 {
			attempt, cancel = context.WithDeadline(ctx, time.Now().Add(time.Until(deadline)/time.Duration(len(addrs)-i)))
		}
		c, err := r.tnet.DialContextTCPAddrPort(attempt, netip.AddrPortFrom(a, uint16(port)))
		cancel()
		if err == nil {
			return c, nil
		}
		lastErr = err
	}
	if lastErr == nil {
		lastErr = errors.New("нет адресов для " + host)
	}
	return nil, lastErr
}
