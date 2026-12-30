# Ingestão NDJSON

## Endpoint

`POST /v1/ingest/events` consome `application/x-ndjson` e exige o escopo de ingestão no header `X-Ingest-Token`. O servidor compara o SHA-256 do token recebido com `INGEST_TOKEN_SHA256`; o token em texto puro não é armazenado na configuração. Token não configurado desabilita a rota (503); token ausente/inválido retorna 401.

Cada linha é validada independentemente. A API aceita até 256 eventos por lote, 256 KiB por linha e 4 MiB por corpo. A camada HTTP também limita o corpo antes de entregar o byte array ao controller.

## Idempotência e confirmação

A linha JSON original é preservada e comparada byte a byte (após remover somente LF/CRLF do transporte). Novo evento retorna `persisted` somente após o commit SQLite; retry idêntico retorna `duplicate`; o mesmo `event_id` com bytes diferentes retorna `conflict` e `EVENT_ID_PAYLOAD_MISMATCH`. Registros inválidos retornam `rejected` com código sem ecoar payload.

Cada evento válido é persistido em sua própria transação curta. Um erro de banco interrompe a requisição com erro HTTP, sem produzir confirmação positiva para o evento cuja transação falhou. Eventos anteriores já commitados podem ser confirmados e reenviados com segurança.

## Formato mínimo

Envelope v1 exige `schema_version=1.0`, `event_id` UUID, `event_type` não vazio, `match.match_id` UUID e `payload` objeto. `occurred_at` é opcional e, quando presente, deve ser RFC 3339. Campos desconhecidos são preservados no JSON original.
