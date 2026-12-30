# Arquitetura e decisões — API de dados TFT

**Status:** contrato inicial aprovado para orientar a implementação.  
**Versão do documento:** 1.0  
**Escopo:** servidor e persistência histórica de dados estruturados enviados pelo Viewer.

## 1. Objetivo e limites

O serviço recebe, valida estruturalmente, persiste e disponibiliza leitura paginada dos eventos produzidos pelo Viewer. Ele é um repositório de evidências, não um componente de jogo nem uma ferramenta de análise.

Responsabilidades:
- aceitar eventos e metadados de partidas;
- preservar o evento original recebido;
- garantir ingestão idempotente e confirmação somente após persistência;
- permitir consultas autenticadas, somente leitura e paginadas;
- registrar integridade, lacunas e estado de finalização da partida.

Não é responsabilidade do serviço:
- executar PPO, inferência, treinamento, recompensas ou lógica do jogo;
- criar auditorias, dashboards, relatórios ou exports JSONL/CSV/Markdown;
- alterar a captura do Viewer ou os logs humanos `.tft`;
- substituir a outbox local por outro histórico local.

## 2. Topologia

```text
TFT Manager / Viewer
  ├─ captura eventos estruturados
  ├─ cria event_id e sequências
  ├─ grava eventos pendentes na outbox local
  ├─ envia lotes para HTTPS API
  └─ remove da outbox somente IDs confirmados
                 |
                 v
        HTTPS / API Micronaut
          ├─ autenticação e limites
          ├─ validação do envelope
          ├─ ingestão idempotente
          ├─ consultas paginadas read-only
          └─ integridade/finalização
                 |
                 v
          SQLite na VPS
          fonte histórica oficial

Viewer ──> oito logs humanos .tft ──> GitHub (destino de logs)
```

A outbox guarda somente itens ainda não confirmados, com retry e backoff. Após confirmação persistida pela API, o Viewer pode removê-los. Não manter cópia histórica permanente no PC.

## 3. Forma de implantação

- Java 21, Micronaut HTTP Server Netty e SQLite JDBC.
- Um processo/instância da aplicação e um banco SQLite local ao processo.
- SQL explícito e migrações versionadas; sem ORM pesado.
- Sem Redis, PostgreSQL, Kubernetes, broker, serviço de filas ou Docker obrigatório.
- Configuração externa por variáveis de ambiente/arquivo fora do repositório.
- SQLite em disco local persistente da VPS; não usar filesystem de rede.
- HTTPS na borda. Se houver reverse proxy, ele termina TLS e encaminha apenas para loopback/rede privada.
- Nunca expor o arquivo SQLite, WAL ou SHM diretamente pela rede.

SQLite admite múltiplos leitores, mas apenas um escritor por vez. A aplicação deve serializar/limitar escrita, usar transações curtas e tratar SQLITE_BUSY com timeout e resposta retryable. Não executar tarefas pesadas no event loop HTTP.

## 4. Envelope e preservação

O contrato está em [event-contract-v1.md](event-contract-v1.md).

- Cada evento tem um `event_id` criado pelo Viewer antes de entrar na outbox.
- O mesmo ID e os mesmos bytes do evento são reutilizados em todos os retries.
- O evento contém identidade de partida, produtor, tipo, timestamp de ocorrência, sequências disponíveis e `payload`.
- O servidor persiste o JSON original completo recebido por linha, antes de qualquer projeção.
- Campos desconhecidos e campos opcionais ausentes não são descartados nem preenchidos com valores inventados.
- Colunas indexadas são projeções auxiliares para busca. O JSON original continua sendo a evidência autoritativa.
- `schema_version` versiona o envelope. Mudanças incompatíveis exigem nova versão; consumidores devem tolerar campos adicionais compatíveis.

O transporte NDJSON usa uma linha compacta por evento. Isso permite preservar exatamente os bytes UTF-8 da linha de cada evento (sem o delimitador LF), inclusive propriedades desconhecidas e ordem/representação dos valores JSON. Não normalizar nem reserializar o conteúdo antes de persistir.

## 5. Identidade e ordenação

- `match_id`: UUID gerado pelo Viewer e estável durante toda a partida.
- `engine_instance_id` e `engine_match_id`: identificadores de origem quando disponíveis; não substituem `match_id`.
- `player_id`: identificador estável dentro da partida, criado pelo produtor. Seat/posição é atributo, não identidade.
- `global_sequence`: sequência crescente por partida, quando o produtor consegue garantir essa ordem.
- `player_sequence`: sequência crescente por jogador dentro da partida.
- `decision_sequence`: sequência de decisão do agente/jogador, quando aplicável.
- `event_id`: UUID único por evento e chave de idempotência.

Sequências são opcionais quando não existem na origem; nunca sintetizar silenciosamente uma sequência para preencher lacuna. Eventos fora de ordem podem ser aceitos e persistidos; ordenação de consulta é determinística por sequência disponível, timestamp e event_id. Lacunas são registradas como lacunas, não corrigidas pelo servidor.

## 6. Idempotência e confirmação

A chave de deduplicação é `event_id`:
- ID inexistente: persistir.
- ID existente com conteúdo original idêntico: responder `duplicate`/já persistido, sem criar outra linha.
- ID existente com conteúdo diferente: conflito explícito; nunca sobrescrever o evento original.
- Falha antes do commit: não confirmar o evento.
- A confirmação HTTP só é enviada depois que a transação SQLite correspondente foi commitada.

Um lote não é uma transação global obrigatória. A resposta informa o resultado por evento, permitindo retry seguro dos IDs não confirmados. Cliente deve reenviar exatamente o mesmo evento/ID após timeout ou conexão interrompida.

## 7. Categorias de evento

O contrato não força todos os tipos a terem payloads idênticos. `event_type` identifica a semântica; `payload` contém o conteúdo original específico do tipo.

Tipos iniciais recomendados:
- `match.started`, `match.metadata`, `match.finalization_requested`;
- `player.joined`, `player.metadata`;
- `ppo.decision` — observation/context, logits, action_mask, probabilidades, estratégia e identidade temporal, quando capturados;
- `action.execution` — ação selecionada/executada, origem, fallback/forced e resultado, quando capturados;
- `strategy.observed`, `snapshot.captured`;
- `economy.observed`, `reward.recorded`;
- `engine.event`, `diagnostic.recorded`.

Essa lista é extensível. A API não deve rejeitar um novo `event_type` apenas por não conhecê-lo, desde que o envelope estrutural e os limites sejam válidos. Tipos desconhecidos ficam preservados e consultáveis como eventos genéricos.

## 8. Integridade e finalização

Finalização é uma declaração do produtor, não uma suposição do servidor. O manifesto de finalização deve conter, quando disponíveis:
- contagens esperadas por categoria/jogador;
- maior sequência global e por jogador;
- hashes SHA-256 dos conjuntos/segmentos definidos pelo contrato;
- instante de encerramento e versão do manifesto.

Estados previstos: `open`, `finalization_pending`, `complete`, `incomplete` e `conflict`. A API compara manifesto com o que foi persistido. Eventos tardios podem ser aceitos e devem reabrir/reavaliar a integridade; nunca marcar partida completa se houver divergência não resolvida.

A definição detalhada do endpoint e do formato do manifesto será fechada na issue de finalização, mantendo os identificadores e sequências deste contrato.

## 9. Leitura

Consultas exigem autenticação e são somente leitura. Usar paginação por cursor com ordenação estável; limitar page size, intervalo e tamanho da resposta. Nunca carregar uma partida inteira em memória por padrão. O consumidor de auditoria não recebe credencial de ingestão.

## 10. Segurança e operação

- Credenciais de ingestão e leitura separadas, com escopos distintos.
- Segredos apenas em configuração externa; nunca em Git, logs ou mensagens de erro.
- HTTPS obrigatório fora de loopback/rede privada.
- Rate limits e limites de corpo, lote, concorrência e tempo.
- Backup consistente do SQLite respeitando WAL, cópia externa e teste periódico de restauração.
- O banco e seus arquivos auxiliares nunca são publicados no GitHub.

## 11. Repositórios e artefatos

Este repositório contém o código, a documentação e os testes da API. Não recebe dados estruturados de partidas (SQLite/WAL, JSONL, snapshots, logits, dumps, exports ou relatórios).

Os oito logs humanos `.tft` continuam sendo produzidos localmente pelo Viewer e publicados no GitHub no destino de logs do projeto. Eles não substituem a evidência estruturada armazenada na VPS.

## 12. Decisões adiadas

Não fazem parte desta issue: endpoints de negócio, esquema físico definitivo do SQLite, autenticação implementada, migrações, integração do Viewer, backup automatizado e tuning medido na VPS. Essas entregas pertencem às issues seguintes.
