# Third-party notices / Üçüncü taraf bildirimleri

PocketLab's own code is MIT-licensed (see `LICENSE`). The release APKs bundle the following unmodified,
official binaries, each under its own license. Exact versions are listed in each release's notes.

| Component | License | Source |
|---|---|---|
| File Browser | Apache-2.0 | https://github.com/filebrowser/filebrowser |
| Caddy | Apache-2.0 | https://github.com/caddyserver/caddy |
| Syncthing | MPL-2.0 | https://github.com/syncthing/syncthing |
| NanoHTTPD (library) | BSD-3-Clause | https://github.com/NanoHttpd/nanohttpd |

The binaries are downloaded unmodified from the projects' official GitHub releases at build time by
`scripts/fetch-binaries.sh`. The corresponding source code for each is available at the links above, at the
version tag listed in the release notes (MPL-2.0 requires that the source of Syncthing remain available).

PocketLab is not affiliated with or endorsed by these projects.
