# Orçamento inicial de recursos e limites

**Objetivo:** começar com limites explícitos para uma VPS Linux de 1 GB RAM, evitando crescimento ilimitado de memória, concorrência e consultas.

> Estes valores são hipóteses iniciais de proteção, não uma promessa de capacidade. Devem ser medidos no hardware, sistema operacional, filesystem e versão de Java reais antes de produção. A VPS também precisa de memória para kernel, page cache, SSH, proxy/TLS e demais serviços do sistema.

## 1. Perfil de implantação

- Uma JVM, uma instância e um banco SQLite em disco local.
- Sem Redis, PostgreSQL, broker, Kubernetes, cluster ou workers distribuídos.
- SQLite WAL para concorrência entre leitores e escritor serializado.
- Sem carregar partidas inteiras, arrays de eventos completos ou resultados sem paginação.
- Sem executar geração de relatórios, agregações históricas pesadas ou processamento PPO na API.

## 2. Limites iniciais do protocolo

| Recurso | Limite inicial | Motivo / comportamento |
|---|---:|---|
| Corpo HTTP de ingestão | 4 MiB | Rejeitar antes de buffer ilimitado. |
| Evento/linha NDJSON | 1 MiB | Acomodar snapshots de decisão completos sem fragmentar a semântica do evento; limite individual continua explícito. |
| Eventos por lote | 256 | Limitar transação, tempo e resposta. |
| Executor de operações JDBC | 4 threads + fila limitada de 32 | Fila cheia retorna 503 retryable; não cria threads nem fila ilimitadas. |
| Escritas SQLite simultâneas | 1 efetiva | SQLite serializa escritores; transações curtas. |
| Rate limit | 60 ingestões/min, 120 consultas/min por token e 600/min global | Proteção em memória por instância; proxy deve adicionar limite por IP. |
| Page size padrão | 50 | Resposta previsível. |
| Page size máximo | 100 | Nunca aceitar paginação ilimitada. |
| Resposta de consulta | 1 MiB | Evitar serialização/resposta excessiva. |
| Timeout de requisição | 15 s | Cliente deve retry de forma idempotente. |
| SQLite busy timeout | 5 s | Espera limitada por lock; depois retornar erro retryable. |
| Janela máxima de consulta | 1 partida por chamada | Não permitir varredura global sem paginação/limites. |

Limites de body precisam existir também no proxy, se houver. O limite da aplicação não substitui o limite da borda. Respostas acima do orçamento devem ser paginadas ou rejeitadas, nunca truncadas silenciosamente.

## 3. JVM: ponto de partida para benchmark

Configuração inicial sugerida, sujeita a medição:

    -Xms64m
    -Xmx384m
    -XX:MaxMetaspaceSize=128m
    -XX:ReservedCodeCacheSize=64m
    -Xss512k
    -XX:+ExitOnOutOfMemoryError

O heap máximo não representa o RSS total. Metaspace, code cache, stacks, buffers diretos, Netty, bibliotecas nativas, SQLite, JVM e page cache também consomem memória. Medir RSS real do processo e memória disponível do host em carga representativa. Se o host não mantiver margem segura, reduzir heap/concurrency ou rever a VPS antes de liberar produção.

Não definir Xms igual ao Xmx sem medição; manter heap inicial pequeno reduz pressão em repouso.

## 4. Concorrência e SQLite

- Um único caminho de escrita serializado; não criar pool grande de conexões escritoras.
- Transações curtas e limitadas a um lote pequeno.
- Não manter transação aberta enquanto aguarda rede ou cliente.
- Ativar WAL, foreign keys e busy timeout em cada conexão.
- Configurar explicitamente a política de sincronização; priorizar durabilidade e documentar qualquer relaxamento.
- Fazer checkpoint controlado; não apagar manualmente arquivos -wal ou -shm.
- Consultas devem usar índices, cursores e limites; evitar SELECT * de partidas inteiras.
- Operações de backup devem usar mecanismo SQLite consistente, respeitando WAL.

## 5. HTTP e execução

- Netty event loop não executa SQL bloqueante nem serialização pesada; encaminhar operações de banco para executor bloqueante pequeno e limitado.
- Limitar fila do executor; fila cheia retorna erro retryable/backpressure, não acumula trabalho indefinidamente.
- Não registrar payloads, logits, tokens ou credenciais em logs.
- Respostas de ingestão pequenas: IDs e status, sem ecoar o evento.
- Desabilitar compressão de respostas grandes se aumentar custo de CPU sem benefício comprovado; avaliar compressão de request apenas após medir.
- Timeouts devem cobrir leitura do corpo, espera por banco e escrita da resposta.

## 6. Política de retry

- Cliente mantém evento na outbox até receber persisted ou duplicate.
- Em timeout, conexão interrompida, 429, 502, 503, 504 ou erro SQLite retryable, manter evento e aplicar backoff exponencial com jitter.
- Em conflito de ID/conteúdo, não sobrescrever nem descartar automaticamente; marcar para diagnóstico.
- Erros permanentes de schema/limite exigem correção ou envio posterior, nunca apagar silenciosamente o evento.
- Servidor não confirma evento antes do commit.

## 7. Medição obrigatória antes da produção

Registrar em teste controlado:
- versão da JVM, Micronaut, SQLite JDBC, kernel e filesystem;
- memória total da VPS e serviços concorrentes;
- RSS de repouso e pico, heap usado, metaspace e buffers diretos quando disponíveis;
- CPU média/pico, latência p50/p95/p99 e taxa de ingestão;
- tamanho do banco, WAL e crescimento por partida;
- tempo de commit, ocorrência de SQLITE_BUSY e duração de checkpoint;
- carga com oito jogadores e volume representativo, incluindo eventos PPO e payloads grandes.

Não inferir capacidade de produção a partir de teste local sem registrar a diferença de hardware. Se RSS, latência ou crescimento do WAL ameaçarem a margem do host, reduzir limites ou aumentar recursos da VPS.

## 8. Segurança mínima de exposição

- Tokens independentes para ingestão e leitura; configuração guarda somente SHA-256 hexadecimal dos tokens. Rate limit por token e global.
- API somente em loopback/rede privada atrás de HTTPS, ou TLS direto corretamente configurado.
- Firewall bloqueia acesso público ao SQLite e portas internas.
- Tokens de ingestão e leitura separados, escopos distintos e rotação documentada.
- Rate limit por token/IP e limites de corpo/batch no proxy e na aplicação.
- CORS fechado por padrão; não é mecanismo de autenticação.
- Não incluir segredo em URL, query string, log, stack trace ou mensagem de erro.

A implementação concreta de autenticação, rate limiting e deployment será entregue nas issues próprias.
