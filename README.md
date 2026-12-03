# TFT Manager — Logs de Auditoria

Repositório privado dedicado ao armazenamento de sessões completas publicadas pelo Viewer do TFT Manager.

## Estrutura

Cada partida publicada cria um snapshot imutável:

`sessions/<match_id>/<snapshot_id>/publication_manifest.json`

O ponteiro da publicação mais recente fica em:

`sessions/<match_id>/latest.json`

Os arquivos originais são divididos em partes pequenas, com hashes SHA-256 para validação. Arquivos UTF-8 permanecem legíveis; conteúdo binário ou não UTF-8 é codificado em Base64 com indicação no manifesto.

Este repositório não recebe código do projeto, checkpoints de treinamento ou segredos. O token de publicação deve permanecer somente na configuração local do Viewer e ter permissão Contents: Read and write restrita a este repositório.

Não coloque credenciais, tokens ou dados de outras aplicações neste repositório.