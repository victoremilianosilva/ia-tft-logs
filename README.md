# TFT Manager — API de dados de auditoria

Repositório da aplicação que recebe e mantém, na VPS, os dados estruturados capturados pelo Viewer do TFT Manager.

## Arquitetura

- Java 21 + Micronaut HTTP Server Netty + SQLite via JDBC.
- Uma aplicação, um processo e um arquivo SQLite.
- API REST para ingestão e consulta paginada.
- Servidor MCP remoto read-only em `/mcp`, compartilhando os mesmos controladores e banco SQLite da API REST.
- A API recebe e disponibiliza eventos; não executa auditorias, treinamento, inferência ou geração de relatórios.
- O Viewer mantém uma outbox local durável até a confirmação da API.
- Os oito logs humanos `.tft` continuam sendo gerados localmente pelo Viewer.

## Política de conteúdo

Este repositório contém código, documentação e testes. Não publicar dados de partidas, bancos SQLite/WAL, eventos JSON/JSONL, logits, checkpoints, exports ou relatórios. Nunca commitar tokens, credenciais ou chaves privadas.

## Desenvolvimento

Requisitos: JDK 21 e Maven 3.9+.

```bash
mvn clean verify
mvn mn:run
```

A aplicação inicia em `127.0.0.1:8080`. Health checks:

- `GET /health/live`
- `GET /health/ready`

REST: [docs/read-only-query.md](docs/read-only-query.md)  
MCP: [docs/mcp.md](docs/mcp.md)  
Segurança e operação: [docs/security.md](docs/security.md)

## Estado

Ingestão, consulta read-only, proteção de recursos e finalização/integridade de partidas estão implementadas. O servidor MCP oferece as mesmas consultas em ferramentas read-only. Operação Linux e hardening de deploy permanecem acompanhados separadamente.
