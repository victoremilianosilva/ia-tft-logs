# TFT Manager — API de dados de auditoria

Repositório do servidor monolítico que recebe e mantém, na VPS, os dados estruturados capturados pelo Viewer do TFT Manager.

## Arquitetura aprovada

- Java 21 + Micronaut HTTP Server + SQLite via JDBC.
- Uma aplicação, um processo e um arquivo SQLite na VPS.
- A VPS é a fonte histórica oficial dos dados estruturados.
- A API recebe eventos; não executa auditorias, treinamento, inferência ou geração de relatórios.
- O Viewer mantém apenas uma outbox local durável para eventos ainda não confirmados pela API. A outbox não é um histórico alternativo.
- O Viewer continua gerando os oito logs humanos `.tft` localmente. Esses logs são publicados no GitHub conforme o fluxo operacional do projeto.

## Política de conteúdo deste repositório

Este repositório contém **código, documentação e testes** da API. Não publicar aqui dados de partidas ou artefatos operacionais: bancos SQLite/WAL, eventos JSON/JSONL, snapshots estruturados, logits, dumps, checkpoints, exports ou relatórios de auditoria. Os logs `.tft` são os únicos artefatos de sessão destinados à publicação no GitHub, no destino de logs definido pelo projeto — não neste repositório de código da API.

Nunca commitar tokens, credenciais, chaves privadas ou dados de outras aplicações.

## Documentação

- [Arquitetura e decisões](docs/architecture.md)
- [Contrato de eventos v1](docs/event-contract-v1.md)
- [Orçamento inicial de recursos e limites](docs/resource-budget.md)

Os limites numéricos são valores iniciais conservadores, não garantias de capacidade. Devem ser medidos na VPS real antes de produção e ajustados com evidência.

## Estado

A documentação define o contrato antes da implementação dos endpoints. A integração do Viewer, persistência, autenticação e operação Linux serão entregues nas issues subsequentes.
