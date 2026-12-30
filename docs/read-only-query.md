# API de consulta read-only

Base URL: `/api/v1`. Todas as rotas são somente leitura e retornam dados estruturados armazenados, sem produzir resumo ou substituir o payload original. Exigem `X-Read-Token`, validado contra `READ_TOKEN_SHA256`, exceto quando o modo temporário `AUTH_DISABLED=true` estiver explicitamente habilitado.

## Rotas

- `GET /matches?limit=50&cursor=` — partidas em ordem estável por `last_received_at, match_id`.
- `GET /matches/{matchId}` — metadados da partida.
- `GET /matches/{matchId}/events` — eventos, com filtros opcionais `playerId`, `eventType`, `sequenceMin`, `sequenceMax`, `from` e `to`.
- `GET /matches/{matchId}/decisions` — eventos `ppo.decision`, filtráveis por jogador, sequência e intervalo temporal.
- `GET /matches/{matchId}/players/{playerId}` — feed de eventos do jogador; aceita tipo, sequência e intervalo temporal.
- `GET /matches/{matchId}/diagnostics` — eventos `diagnostic.recorded`, filtráveis por jogador e intervalo.
- `GET /matches/{matchId}/integrity` — estado de integridade e manifesto persistido.
- `GET /matches/{matchId}/integrity/history?limit=50&cursor=` — histórico paginado de finalizações e eventos tardios.

## Paginação e limites

- `limit` default 50; faixa aceita 1–100.
- Cursor opaco Base64URL; ordenação determinística.
- Máximo de 1 MiB por resposta serializada.
- Intervalos temporais usam timestamps ISO armazenados.
- Intervalos de sequência são inclusivos; `sequenceMax=0` significa sem limite superior.
- Cursor inválido ou filtros inconsistentes retornam 400; partida desconhecida retorna 404.

## Resposta

Listas retornam `items` e `nextCursor`. Cada evento inclui identidade, tipo, timestamp, jogador, sequências e `rawPayload` com o envelope JSON original. A API não faz transformações semânticas no conteúdo bruto.

As rotas de consulta não executam operações de escrita e usam os índices definidos na migração inicial.

OpenAPI 3.0: [docs/openapi-query.yaml](openapi-query.yaml).
