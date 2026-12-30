# Persistência SQLite

## Configuração

A aplicação usa um arquivo SQLite local, configurável por `SQLITE_PATH`. O padrão de desenvolvimento é `./data/tft-logs.db`. O diretório é criado na inicialização. O arquivo, WAL e SHM são dados operacionais e nunca devem ser versionados.

A conexão JDBC é aberta por operação, sem pool concorrente. Cada conexão ativa foreign keys, `busy_timeout=5000` e `synchronous=FULL`. O banco usa WAL. A escrita deve permanecer em transações curtas, compatível com o escritor único do SQLite.

## Migrações

Scripts SQL imutáveis ficam em `src/main/resources/db/migration`, com nomes `V{versão}__{descrição}.sql`. A tabela `schema_migrations` registra versão, descrição, SHA-256 e instante de aplicação. Inicialização reaplica apenas versões ausentes e falha se o checksum de uma migração já aplicada mudar. Novas alterações de schema devem criar outro script; nunca editar migração aplicada.

## Modelo inicial

- `matches`: identidade da partida e contagem/recebimento de eventos.
- `match_players`: identidade opaca do jogador dentro da partida; seat é atributo opcional.
- `ingested_events`: envelope bruto original, hash SHA-256 e metadados indexáveis.
- `player_events` / `session_events`: projeções auxiliares para ordenação e consulta.
- `decision_contexts`: referência ao contexto bruto de decisões PPO e estratégia conhecida.
- `diagnostics`: eventos diagnósticos preservados.
- `match_integrity`: estado inicial de integridade e espaço para manifesto de finalização.

O texto JSON original é persistido sem parse/re-serialização. A projeção relacional é auxiliar e nunca substitui a evidência original. Campos ausentes permanecem SQL NULL; não são preenchidos artificialmente.

## Operação e testes

O bean do banco executa as migrações no startup e solicita checkpoint WAL no encerramento normal. O repositório oferece inserção transacional, leitura do JSON original e distinção entre repetição byte-idêntica e conflito de conteúdo para o mesmo event_id.

Execute `mvn clean verify` para validar migração de banco vazio, inicialização repetida, round-trip do JSON e tratamento de duplicata/conflito. Para backup de produção, use a API de backup do SQLite ou um procedimento que respeite WAL; não copie somente o arquivo principal enquanto o banco estiver ativo.
