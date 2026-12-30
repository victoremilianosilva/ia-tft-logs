# API de consulta read-only

Base URL: `/api/v1`. Todas as rotas são somente leitura e retornam dados estruturados armazenados, sem produzir resumo ou substituir o payload original. Exigem o escopo de leitura no header `X-Read-Token`, validado contra `READ_TOKEN_SHA256`.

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
- Cursor opaco Base64URL que carrega a última chave composta; a ordenação é determinística por timestamp de recebimento e ID de evento (ou timestamp e ID da partida).
- Próxima página exclui a chave já vista, evitando repetição e mantendo estabilidade para novos registros que entram depois do cursor.
- Máximo de 1 MiB por resposta serializada; se excedido, a API retorna 413 e o cliente deve reduzir o limite ou restringir filtros.
- Intervalos temporais usam timestamps ISO armazenados (`occurred_at`).
- Intervalos de sequência são inclusivos; `sequenceMax=0` significa sem limite superior.
- Cursor inválido ou filtros de sequência inconsistentes retornam 400; partida desconhecida retorna 404.

## Resposta

Listas retornam `items` e `nextCursor`. Cada evento inclui identidade, tipo, timestamp, jogador, sequências e `rawPayload` com o envelope JSON original. A API não faz transformações semânticas no conteúdo bruto.

As rotas de consulta não executam operações de escrita e usam os índices definidos na migração inicial para match, jogador, tipo, timestamp e sequências.

OpenAPI 3.0 com parâmetros e exemplo de cursor: [docs/openapi-query.yaml](openapi-query.yaml).
