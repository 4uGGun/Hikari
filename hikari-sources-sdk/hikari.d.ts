// @ts-check and editor declarations for Hikari Sources API v1/v2.
declare namespace Hikari {
  type Result<T> = T | Promise<T>;
  type CatalogueRequest = { page: number };
  type SearchRequest = CatalogueRequest & { query: string };
  type IdRequest = { id: string };

  type Settings = Readonly<Record<string, boolean | string | undefined>>;

  interface SettingFields {
    key: string;
    label: string;
    description?: string | null;
  }

  type Setting = SettingFields & (
    | { type: 'switch'; default: boolean }
    | { type: 'select'; default: string; options: { value: string; label: string }[] }
    | { type: 'text'; default: string; maxLength?: number }
  );

  interface Manifest {
    id: string;
    name: string;
    version: number;
    apiVersion: 1 | 2;
    language: string;
    domains?: string[];
    author?: string | null;
    iconUrl?: string | null;
    popular?: boolean;
    latest?: boolean;
    settings?: Setting[];
    torrents?: boolean;
    loginUrl?: string | null;
  }

  interface ListItem {
    id: string;
    title: string;
    poster?: string | null;
  }

  interface Page {
    items: ListItem[];
    hasNext?: boolean;
  }

  interface Details {
    title?: string | null;
    description?: string | null;
    poster?: string | null;
    genres?: string[];
  }

  interface Episode {
    id: string;
    number: number;
    title?: string | null;
  }

  interface ExternalTrack {
    url: string;
    name: string;
  }

  interface Timestamp {
    start: number;
    end: number;
    type: string;
    name?: string | null;
  }

  interface Stream {
    url: string;
    dub?: string | null;
    height?: number | null;
    headers?: Record<string, string>;
    subtitles?: ExternalTrack[];
    audio?: ExternalTrack[];
    timestamps?: Timestamp[];
  }

  interface TitleRequest extends IdRequest {
    title?: string;
    names?: string[];
    queries?: string[];
    year?: number | null;
    kind?: string | null;
    status?: string | null;
    episodes?: number;
    episodesAired?: number;
  }

  interface TorrentChoice { id: string; title: string }
  interface TorrentFile { id: number; path: string; length: number }

  interface Handlers {
    search(input: SearchRequest, settings: Settings): Result<Page>;
    details(input: IdRequest, settings: Settings): Result<Details>;
    episodes(input: TitleRequest, settings: Settings): Result<Episode[]>;
    streams(input: TitleRequest, settings: Settings): Result<Stream[] | TorrentChoice[]>;
    popular?(input: CatalogueRequest, settings: Settings): Result<Page>;
    latest?(input: CatalogueRequest, settings: Settings): Result<Page>;
    findTitle?(input: TitleRequest, settings: Settings): Result<ListItem | null>;
    resolveTorrent?(input: IdRequest, settings: Settings): Result<{ magnet: string }>;
    selectTorrentFile?(input: IdRequest & { files: TorrentFile[] }, settings: Settings): Result<number | null>;
  }

  interface FetchOptions {
    method?: string;
    headers?: Record<string, string>;
    body?: string;
  }

  interface Response {
    readonly status: number;
    readonly ok: boolean;
    readonly url: string;
    readonly headers: Readonly<Record<string, string | undefined>>;
    text(): string;
    json(): unknown;
  }

  function register(handlers: Handlers): void;
  function fetch(url: string, options?: FetchOptions): Promise<Response>;
}
