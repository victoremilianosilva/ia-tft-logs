# TFT Manager — API de dados de auditoria

Repositório do servidor monolítico que recebe e mantém, na VPS, os dados estruturados capturados pelo Viewer do TFT Manager.

## Arquitetura aprovada

- Java 21 + Micronaut HTTP Server Netty + SQLite via JDBC.
- Uma aplicação, um processo e um arquivo SQLite na VPS.
- A VPS é a fonte histórica oficial dos dados estruturados.
- A API recebe eventos; não executa auditorias, treinamento, inferência ou geração de relatórios.
- O Viewer mantém apenas uma outbox local durável para eventos ainda não confirmados pela API. A outbox não é um histórico alternativo.
- O Viewer continua gerando os oito logs humanos `.tft` localmente. Esses logs são publicados no GitHub conforme o fluxo operacional do projeto.

## Política de conteúdo deste repositório

Este repositório contém **código, documentação e testes** da API. Não publicar aqui dados de partidas ou artefatos operacionais: bancos SQLite/WAL, eventos JSON/JSONL, snapshots estruturados, logits, dumps, checkpoints, exports ou relatórios de auditoria. Os logs `.tft` são os únicos artefatos de sessão destinados à publicação no GitHub, no destino de logs definido pelo projeto — não neste repositório de código da API.

Nunca commitar tokens, credenciais, chaves privadas ou dados de outras aplicações.

## Desenvolvimento

Requisitos: JDK 21 e Maven 3.9+.

Na raiz do repositório:

```bash
mvn clean verify
mvn mn:run
```

A aplicação inicia em `127.0.0.1:8080` por padrão. Para alterar o bind/porta, configure `API_HOST` e `API_PORT`. Os endpoints leves de processo são:

- `GET /health/live`
- `GET /health/ready`

A configuração inicial de JVM é conservadora para a VPS de 1 GB; os limites ainda precisam ser medidos no ambiente real antes de produção. Consulte [guia de desenvolvimento](docs/development.md).

## Documentação

- [Arquitetura e decisões](docs/architecture.md)
- [Contrato de eventos v1](docs/event-contract-v1.md)
- [Orçamento inicial de recursos e limites](docs/resource-budget.md)
- [Guia de desenvolvimento e execução](docs/development.md)
- [Persistência SQLite e migrações](docs/sqlite-persistence.md)
- [API de consulta read-only e paginação](docs/read-only-query.md)
- [Finalização de partida e integridade](docs/match-finalization.md)
- [Segurança, limites e proxy HTTPS](docs/security.md)

## Estado

A base executável Micronaut, os endpoints de health/readiness, persistência SQLite, ingestão HTTP, consulta paginada read-only, segurança e proteção de recursos estão implementados. Finalização de partida e verificação de integridade estão em revisão na API-07; operação Linux permanece na issue subsequente.
