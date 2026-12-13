// awgproxy — the WireGuard / AmneziaWG tunnel of Hikari («Настройки → Сеть»).
//
// No system VPN: the tunnel lives in this process (amneziawg-go over the gVisor netstack), and the app reaches it
// through a proxy on 127.0.0.1 that speaks both SOCKS5 (OkHttp) and HTTP with CONNECT (WebView). Only the traffic
// of Hikari goes through it; other VPNs on the phone are not touched.
//
//	awgproxy genkey
//	    prints "<private key> <public key>" in base64 (for a new WARP account)
//	awgproxy run -listen 127.0.0.1:PORT -address 172.16.0.2/32,fd01::2/128 -dns 1.1.1.1 -mtu 1280
//	    reads the device configuration (WireGuard UAPI, keys in hex, the endpoint as ip:port) from stdin up to a
//	    line "end", then keeps reading stdin: its end (the app is gone) ends the tunnel.
//
// Stdout: "ready <port>" once the proxy listens, "handshake <unix seconds>" after each new handshake, "error <text>".
package main

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/base64"
	"encoding/binary"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/netip"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"

	"github.com/amnezia-vpn/amneziawg-go/conn"
	"github.com/amnezia-vpn/amneziawg-go/device"
	"github.com/amnezia-vpn/amneziawg-go/tun/netstack"
	"golang.org/x/crypto/curve25519"
)

var out = struct {
	sync.Mutex
	w *bufio.Writer
}{w: bufio.NewWriter(os.Stdout)}

func say(format string, args ...any) {
	out.Lock()
	defer out.Unlock()
	fmt.Fprintf(out.w, format+"\n", args...)
	out.w.Flush()
}

func main() {
	if len(os.Args) < 2 {
		fmt.Fprintln(os.Stderr, "usage: awgproxy genkey | run ...")
		os.Exit(2)
	}
	switch os.Args[1] {
	case "genkey":
		genkey()
	case "run":
		if err := run(os.Args[2:]); err != nil {
			say("error %s", oneLine(err.Error()))
			os.Exit(1)
		}
	default:
		fmt.Fprintln(os.Stderr, "unknown command", os.Args[1])
		os.Exit(2)
	}
}

func genkey() {
	var private [32]byte
	if _, err := rand.Read(private[:]); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	// A Curve25519 private key, clamped as WireGuard does.
	private[0] &= 248
	private[31] = (private[31] & 127) | 64
	public, err := curve25519.X25519(private[:], curve25519.Basepoint)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	fmt.Println(base64.StdEncoding.EncodeToString(private[:]), base64.StdEncoding.EncodeToString(public))
}

func run(args []string) error {
	flags := flag.NewFlagSet("run", flag.ContinueOnError)
	listen := flags.String("listen", "127.0.0.1:0", "where the proxy listens")
	addresses := flags.String("address", "", "addresses of the interface, comma-separated (with or without /prefix)")
	dns := flags.String("dns", "1.1.1.1", "DNS servers inside the tunnel, comma-separated")
	mtu := flags.Int("mtu", 1280, "MTU of the interface")
	if err := flags.Parse(args); err != nil {
		return err
	}
	local, err := parseAddrs(*addresses)
	if err != nil || len(local) == 0 {
		return fmt.Errorf("неверный Address: %q", *addresses)
	}
	servers, err := parseAddrs(*dns)
	if err != nil || len(servers) == 0 {
		return fmt.Errorf("неверный DNS: %q", *dns)
	}

	stdin := bufio.NewReader(os.Stdin)
	var uapi strings.Builder
	for {
		line, err := stdin.ReadString('\n')
		if strings.TrimSpace(line) == "end" {
			break
		}
		uapi.WriteString(line)
		if err != nil {
			return errors.New("нет конфигурации")
		}
	}

	tun, tnet, err := netstack.CreateNetTUN(local, servers, *mtu)
	if err != nil {
		return err
	}
	verbose := func(string, ...any) {}
	if os.Getenv("AWG_VERBOSE") != "" {
		verbose = func(format string, args ...any) { fmt.Fprintf(os.Stderr, "awg: "+format+"\n", args...) }
	}
	logger := &device.Logger{
		Verbosef: verbose,
		Errorf:   func(format string, args ...any) { fmt.Fprintf(os.Stderr, "awg: "+format+"\n", args...) },
	}
	dev := device.NewDevice(tun, conn.NewDefaultBind(), logger)
	if err := dev.IpcSet(uapi.String()); err != nil {
		return fmt.Errorf("конфигурация: %w", err)
	}
	if err := dev.Up(); err != nil {
		return err
	}
	defer dev.Close()

	ln, err := net.Listen("tcp", *listen)
	if err != nil {
		return err
	}
	defer ln.Close()
	names := newResolver(tnet, local, servers)
	say("ready %d", ln.Addr().(*net.TCPAddr).Port)

	go watchHandshakes(dev)
	go func() {
		// The app closes stdin (or dies): the tunnel goes with it.
		io.Copy(io.Discard, stdin)
		ln.Close()
	}()

	for {
		c, err := ln.Accept()
		if err != nil {
			return nil
		}
		go serve(c, names)
	}
}

func parseAddrs(s string) ([]netip.Addr, error) {
	var list []netip.Addr
	for _, part := range strings.Split(s, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		if strings.Contains(part, "/") {
			p, err := netip.ParsePrefix(part)
			if err != nil {
				return nil, err
			}
			list = append(list, p.Addr())
			continue
		}
		a, err := netip.ParseAddr(part)
		if err != nil {
			return nil, err
		}
		list = append(list, a)
	}
	return list, nil
}

func watchHandshakes(dev *device.Device) {
	var last int64
	for {
		time.Sleep(time.Second)
		state, err := dev.IpcGet()
		if err != nil {
			return
		}
		for _, line := range strings.Split(state, "\n") {
			if v, ok := strings.CutPrefix(line, "last_handshake_time_sec="); ok {
				if t, _ := strconv.ParseInt(v, 10, 64); t > last {
					last = t
					say("handshake %d", t)
				}
			}
		}
	}
}

// serve tells SOCKS5 (its first byte is 5) from HTTP and answers in kind.
func serve(c net.Conn, tnet *resolver) {
	defer c.Close()
	r := bufio.NewReader(c)
	c.SetReadDeadline(time.Now().Add(30 * time.Second))
	first, err := r.Peek(1)
	if err != nil {
		return
	}
	if first[0] == 5 {
		socks(c, r, tnet)
	} else {
		httpProxy(c, r, tnet)
	}
}

func dial(tnet *resolver, address string) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	return tnet.dial(ctx, address)
}

// socks is SOCKS5 without authentication, CONNECT only (RFC 1928).
func socks(c net.Conn, r *bufio.Reader, tnet *resolver) {
	head := make([]byte, 2)
	if _, err := io.ReadFull(r, head); err != nil {
		return
	}
	if _, err := io.ReadFull(r, make([]byte, head[1])); err != nil {
		return
	}
	c.Write([]byte{5, 0})
	req := make([]byte, 4)
	if _, err := io.ReadFull(r, req); err != nil {
		return
	}
	var host string
	switch req[3] {
	case 1:
		ip := make([]byte, 4)
		if _, err := io.ReadFull(r, ip); err != nil {
			return
		}
		host = net.IP(ip).String()
	case 3:
		n, err := r.ReadByte()
		if err != nil {
			return
		}
		name := make([]byte, n)
		if _, err := io.ReadFull(r, name); err != nil {
			return
		}
		host = string(name)
	case 4:
		ip := make([]byte, 16)
		if _, err := io.ReadFull(r, ip); err != nil {
			return
		}
		host = net.IP(ip).String()
	default:
		c.Write([]byte{5, 8, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	portBytes := make([]byte, 2)
	if _, err := io.ReadFull(r, portBytes); err != nil {
		return
	}
	if req[1] != 1 {
		c.Write([]byte{5, 7, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	target, err := dial(tnet, net.JoinHostPort(host, strconv.Itoa(int(binary.BigEndian.Uint16(portBytes)))))
	if err != nil {
		c.Write([]byte{5, 5, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer target.Close()
	c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
	c.SetReadDeadline(time.Time{})
	pipe(c, r, target)
}

// httpProxy is CONNECT for HTTPS and a single request for plain HTTP (the connection closes after it).
func httpProxy(c net.Conn, r *bufio.Reader, tnet *resolver) {
	req, err := http.ReadRequest(r)
	if err != nil {
		return
	}
	if req.Method == http.MethodConnect {
		target, err := dial(tnet, req.Host)
		if err != nil {
			io.WriteString(c, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
			return
		}
		defer target.Close()
		io.WriteString(c, "HTTP/1.1 200 Connection Established\r\n\r\n")
		c.SetReadDeadline(time.Time{})
		pipe(c, r, target)
		return
	}
	if req.URL.Host == "" {
		io.WriteString(c, "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n")
		return
	}
	address := req.URL.Host
	if req.URL.Port() == "" {
		address = net.JoinHostPort(req.URL.Hostname(), "80")
	}
	target, err := dial(tnet, address)
	if err != nil {
		io.WriteString(c, "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n")
		return
	}
	defer target.Close()
	req.Header.Del("Proxy-Connection")
	req.Header.Del("Proxy-Authorization")
	req.Close = true
	c.SetReadDeadline(time.Time{})
	if err := req.Write(target); err != nil {
		return
	}
	io.Copy(c, target)
}

func pipe(c net.Conn, r *bufio.Reader, target net.Conn) {
	done := make(chan struct{}, 2)
	go func() {
		io.Copy(target, r)
		if t, ok := target.(interface{ CloseWrite() error }); ok {
			t.CloseWrite()
		}
		done <- struct{}{}
	}()
	go func() {
		io.Copy(c, target)
		if t, ok := c.(*net.TCPConn); ok {
			t.CloseWrite()
		}
		done <- struct{}{}
	}()
	<-done
	// One side is over: the other gets a little time to finish, then both close (defer in the callers).
	select {
	case <-done:
	case <-time.After(30 * time.Second):
	}
}

func oneLine(s string) string { return strings.ReplaceAll(s, "\n", " ") }
