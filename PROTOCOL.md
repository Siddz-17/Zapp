# Zapp protocol v1

Every Zapp device (Android, Mac, Windows) is both a sender and a receiver.
Devices talk directly over the local network. There is no cloud relay and no account.

## Discovery

Each device runs an HTTP server on a random port and advertises it over mDNS / DNS-SD:

- Service type: `_zapp._tcp.local`
- TXT records: `id` (stable UUID), `name` (device name), `platform` (`android` | `mac` | `windows` | `linux`), `v` (`1`)

## HTTP API

All paths are under `/zapp/v1`. Bodies are JSON unless noted.

### `GET /info`
Returns `{ id, name, platform, v }`.

### `POST /offer`
```json
{
  "sender": { "id": "…", "name": "Pixel 9", "platform": "android" },
  "items": [
    { "id": "a1", "kind": "file", "name": "IMG_0042.jpg", "size": 2381120, "mime": "image/jpeg", "sha256": "…hex…" },
    { "id": "a2", "kind": "url",  "text": "https://example.com" },
    { "id": "a3", "kind": "text", "text": "hello" }
  ]
}
```
The receiver holds the request open until the user accepts or declines (or 60 s pass).
Devices the user marked "Always accept" are accepted at once.

Response: `{ "accepted": true, "sessionId": "…", "token": "…" }` or `{ "accepted": false, "reason": "declined" | "timeout" | "busy" }`.

`url` and `text` items are delivered inside the offer itself and need no upload.

### `PUT /upload/{sessionId}/{itemId}`
Header `X-Zapp-Token: <token>`, `Content-Length` = item size, body = raw bytes.
The receiver streams to a temporary file, checks size and SHA-256, and only then moves the file
into place. Responses: `200 {ok:true}`, `401` bad token, `404` unknown item, `409` already received,
`422` size/hash mismatch (file discarded).

### `POST /done/{sessionId}`
Header `X-Zapp-Token`. Tells the receiver the whole stack has arrived so it can show it grouped.

### `POST /cancel/{sessionId}`
Header `X-Zapp-Token`. Abandons a session and deletes partial files.

## Limits
- Up to 500 items per offer.
- Offer body up to 2 MB (text items up to 256 KB each).
- File names are reduced to a safe basename; duplicates get ` (1)`, ` (2)` …

## Security note (v1)
Traffic is plain HTTP on the local network. A random per-session token stops other devices from
injecting files into a session, and nothing is saved without the receiver's acceptance (or a prior
"Always accept"). TLS with pinned per-device keys is the planned v2 upgrade.

## Direct LAN discovery

If multicast is unavailable, Android can POST its device object plus its listening port as JSON to `/zapp/v1/connect` at the desktop's displayed private IPv4 address. The desktop answers with the same object as GET /info and uses the request source address for the reverse route. Android checks the remembered ID on reconnect, refreshes every 20 seconds while active, and stops when its last receiver or sharing session closes. Desktop expires direct entries after 46 seconds. This exchange grants no automatic acceptance. IDs are self-reported over plain HTTP, so use only trusted networks.
