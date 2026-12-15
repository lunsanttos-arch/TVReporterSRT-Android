# TVReporterSRT Android

[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Aplicativo Android de contribuição ao vivo para TV via SRT.

> **English summary:** Android app for live video contribution to TV over SRT: rear/front camera, microphone, H.264 + AAC, configurable SRT caller (host, port, StreamID, passphrase, latency), 1080p30 and selectable bitrate. The APK builds on GitHub Actions.

Primeira meta funcional:
- câmera traseira/frontal
- microfone
- H.264 + AAC
- SRT Caller
- host, porta, StreamID, passphrase e latência configuráveis
- 1080p30 padrão
- bitrate selecionável
- botão ENTRAR AO VIVO
- mute
- troca de câmera
- build de APK pelo GitHub Actions

Servidor inicial de teste: `192.168.20.53:6767`.

A implementação usa StreamPack 3.2.0 para captura/encode/SRT.

## Santtos broadcast suite

Open-source tools for small TV stations, maintained by
[@lunsanttos-arch](https://github.com/lunsanttos-arch):

- [SanTTos Playout](https://github.com/lunsanttos-arch/santtostv-playout): TV playout and automation (Windows)
- [Santtos Intercom](https://github.com/lunsanttos-arch/Santtos-Intercom): production intercom (browser, Windows, Android, iPhone)
- [TVReporterSRT](https://github.com/lunsanttos-arch/TVReporterSRT) and [TVReporterSRT-Android](https://github.com/lunsanttos-arch/TVReporterSRT-Android): live SRT contribution from phones
- [Santtos Virtual Cable](https://github.com/lunsanttos-arch/Santtos-Virtual-Cable): low-latency virtual audio cable (Windows)
- [SanttosSignage](https://github.com/lunsanttos-arch/SanttosSignage): digital signage player (Android TV)

## License / Licenca

Source code released under the [MIT License](LICENSE). Third-party components
keep their own licenses: [StreamPack](https://github.com/ThibaultBee/StreamPack) (Apache-2.0) and AndroidX libraries (Apache-2.0).
