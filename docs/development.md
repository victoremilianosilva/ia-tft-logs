# Desenvolvimento e execução

## Requisitos

- JDK 21 (a toolchain do Gradle também exige que o JDK esteja disponível para compilação).
- Gradle 8.14.3 ou versão compatível com o plugin Micronaut configurado no projeto.
- Acesso ao Maven Central na primeira compilação para resolver plugins e dependências.

A aplicação não exige Docker, banco de dados externo ou serviços auxiliares nesta etapa.

## Compilar e testar

Na raiz do repositório:

```bash
gradle clean test
```

O build usa Java toolchain 21, UTF-8 e JUnit Platform. O workflow de CI executa a mesma suite com JDK 21 e Gradle 8.14.3.

## Executar localmente

```bash
gradle run
```

Por padrão, o servidor escuta somente em `127.0.0.1:8080`. Configure antes de iniciar:

- `API_HOST`: endereço de bind; padrão `127.0.0.1`.
- `API_PORT`: porta HTTP; padrão `8080`.

Exemplo Linux:

```bash
API_HOST=127.0.0.1 API_PORT=8080 gradle run
```

PowerShell:

```powershell
$env:API_HOST = "127.0.0.1"
$env:API_PORT = "8080"
gradle run
```

## Health checks

- `GET /health/live`: confirma que o processo HTTP responde.
- `GET /health/ready`: readiness leve. Nesta issue não consulta SQLite nem dependências externas; isso será revisto quando a persistência for introduzida.

Ambos retornam JSON com `status=ok` e o nome do check. Não usar esses endpoints como prova de que ingestão ou banco estão operacionais.

## Memória

O `gradle.properties` limita a JVM do processo Gradle. Isso não configura automaticamente a JVM da aplicação executada fora do Gradle nem representa uma medição de RSS. O perfil inicial de operação sugerido está documentado em [resource-budget.md](resource-budget.md) e deverá ser aplicado/ajustado no deploy da issue API-08, após medição.

## Segurança e exposição

O bind padrão é loopback. Não exponha a aplicação diretamente à internet nesta etapa. TLS/reverse proxy, autenticação, rate limiting, limites HTTP e configuração de produção pertencem às issues específicas.
