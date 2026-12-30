# Segurança e operação HTTP

## Credenciais e escopos

Configure dois tokens independentes: ingestão (INGEST_TOKEN_SHA256) e consulta (READ_TOKEN_SHA256). Os valores são hashes SHA-256 hexadecimais de 64 caracteres; nunca configure tokens em texto puro, URLs, arquivos versionados ou logs. Gere cada digest localmente com sha256sum, por exemplo: printf %s 'seu-token' | sha256sum.

Envie o token original somente no header correspondente: X-Ingest-Token para POST /v1/ingest/events, X-Read-Token para GET /api/v1/**. Tokens não são intercambiáveis. Health checks /health/live e /health/ready permanecem públicos e leves. Credencial ausente/inválida retorna 401; método incompatível retorna 405. Hash não configurado deixa a respectiva API protegida indisponível (503).

## Limites e concorrência

| Configuração | Padrão |
|---|---:|
| Corpo HTTP | 4 MiB |
| Linha NDJSON | 256 KiB |
| Eventos por lote | 256 |
| Resposta serializada de consulta | 1 MiB (payload bruto por página limitado a 300 KiB) |
| Consultas por token | 120/min |
| Ingestões por token | 60/min |
| Executor JDBC bloqueante | 4 threads |
| Fila do executor bloqueante | 32 |
| Idle timeout HTTP | 15 s |
| Chaves de rate limit em memória | 256 |

Ajuste por variáveis de ambiente READ_RATE_PER_MINUTE, INGEST_RATE_PER_MINUTE, GLOBAL_RATE_PER_MINUTE, DB_EXECUTOR_THREADS (1–8), DB_EXECUTOR_QUEUE_CAPACITY (1–128), API_HOST, API_PORT e SQLITE_PATH. O executor usa fila limitada e retorna 503 com Retry-After quando saturado. Consultas JDBC têm timeout de 10 s; conexões HTTP aplicam idle/read/write timeout de 15 s. O rate limiter é local ao processo e por token; em uma instância única atende ao desenho atual. O mapa de janelas tem cardinalidade limitada. O executor JDBC tem threads e fila fixas para aplicar backpressure; saturação não cria threads ilimitadas.

CORS permanece desabilitado por padrão. Não habilite origens amplas nem use CORS como autenticação. Não exponha o arquivo SQLite, diretório de dados, WAL/SHM ou porta de administração na rede.

## Proxy HTTPS recomendado

Mantenha a aplicação vinculada a loopback (API_HOST=127.0.0.1) e publique somente o reverse proxy em HTTPS. No proxy, configure limite de corpo de 4 MiB, timeout de leitura/escrita de 15–20 s, limite de conexões e rate limit adicional por IP. Não encaminhe headers de credenciais para access logs; desabilite logs de request body. Restrinja firewall para que a porta 8080 aceite conexões somente de loopback. Configure headers de resposta no proxy: Strict-Transport-Security (somente quando HTTPS estiver sempre ativo), X-Content-Type-Options: nosniff, Referrer-Policy: no-referrer e Cache-Control: no-store.

Exemplo conceitual Nginx: server HTTPS com client_max_body_size 4m, client_body_timeout 15s, send_timeout 20s; encaminhe a aplicação para http://127.0.0.1:8080 com proxy_connect_timeout 3s, proxy_send_timeout 20s e proxy_read_timeout 20s. Configure certificados, firewall, renovação TLS e limitação de conexões no ambiente real. Não habilite API_HOST=0.0.0.0 sem rede privada/firewall e proxy corretamente configurados.

## Segredos e observabilidade

Não registre headers de autenticação, tokens, bodies, payloads ou digests. Respostas de autenticação não incluem valores fornecidos. Rotacione tokens gerando novos valores aleatórios e atualizando os hashes no ambiente, depois reinicie a aplicação. O hash SHA-256 protege contra exposição acidental do segredo em configuração; use tokens aleatórios de alta entropia, não senhas humanas.
