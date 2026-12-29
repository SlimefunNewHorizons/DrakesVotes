<p align="center"><img src="banner.svg" width="100%" alt="DrakesVotes animated banner"></p>

[![CI](https://github.com/SlimefunNewHorizons/DrakesVotes/actions/workflows/ci.yml/badge.svg)](https://github.com/SlimefunNewHorizons/DrakesVotes/actions/workflows/ci.yml)

Votifier vote rewards with daily streaks, a weekly all-sites bonus and per-modality delivery, built for the [DrakesCraft](https://web.drakescraft.cl) network.

## Features

- Listens to `VotifierEvent` (VotifierPlus or Votifier) and ignores unknown players and services.
- Idempotent payouts: each vote is recorded before anything is delivered.
- Per-site cooldown and a global rate limit.
- Daily streak bonus, streak milestones and a weekly bonus for voting on every enabled site.
- Money goes to the sBank wallet of the current modality, or to the fallback modality.
- Item and key commands are held while the player is offline or outside a Slimefun modality (`survival`, `oneblock`, `skyblock`, `onechunk`) and delivered on the next entry.

## Commands

| Command | Permission | Description |
| --- | --- | --- |
| `/votos` (`/votes`, `/dvotes`) | everyone | Voting sites, cooldowns and current streak |
| `/votos reload` | `drakesvotes.admin` | Reload `config.yml` |
| `/votos simular <player> <site>` | `drakesvotes.admin` | Run the full reward pipeline for a site |

## Configuration

Each entry under `sites` needs the `service-name` the listing sends through Votifier. Unknown services are logged, so you can copy the name from the console. Only enabled sites count for the weekly bonus. Rewards live under `per-vote`, `streak` and `weekly-all-sites`; `%player%` is replaced in commands.

Listings that use their own claim plugin can reuse this pipeline by making that plugin run `votos simular {0} <site>` from console.

## Requirements

- Paper or Purpur 1.21+ (production: Purpur 26.2), Java 21+
- sBank 1.5.0
- Optional: VotifierPlus, Vault, Slimefun, DrakesCrates

## Build

```bash
mvn package -Dsbank.jar=/path/to/sBank-1.5.0.jar
```

Build sBank from the [`dev` branch](https://github.com/SlimefunNewHorizons/sbank/tree/dev): it holds the modality API, which the v1.5.0 release does not include. Pushing a `v*` tag builds and publishes a release.

## License

All rights reserved, source-available. See [LICENSE](LICENSE).
