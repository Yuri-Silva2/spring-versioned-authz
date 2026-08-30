# Spring Versioned AuthZ

[English](README.en.md) | **Português**

Cache distribuído de autorização com snapshots de permissões versionados para Spring Boot.

Chamar um serviço de identidade a cada requisição adiciona latência e acopla a disponibilidade da requisição àquele serviço. Um cache local ajuda, mas a revogação de permissões se torna um problema de invalidação distribuída. Este starter combina snapshots de permissões, um cache local versionado, versões monotônicas por tenant, notificações RabbitMQ e atualizações periódicas de versão via Redis.

> [!IMPORTANT]
> Este projeto atualmente não declara um repositório público de artefatos no build. As coordenadas Maven abaixo descrevem o artefato gerado neste repositório; instale-o ou publique-o em um repositório disponível para sua aplicação antes de consumi-lo.

## Conteúdo

- [Por quê](#por-quê)
- [Como funciona](#como-funciona)
- [Início rápido](#início-rápido)
- [Formato padrão de snapshot no Redis](#formato-padrão-de-snapshot-no-redis)
- [Autorização](#autorização)
- [Decisões detalhadas](#decisões-detalhadas)
- [Loaders customizados](#loaders-customizados)
- [Políticas de bypass](#políticas-de-bypass)
- [Invalidação via RabbitMQ](#invalidação-via-rabbitmq)
- [Observabilidade](#observabilidade)
- [Configuração](#configuração)
- [Modelo de consistência](#modelo-de-consistência)
- [Cenários de falha](#cenários-de-falha)
- [Arquitetura](#arquitetura)
- [Trade-offs](#trade-offs)
- [Limitações](#limitações)
- [Testes](#testes)

## Por quê

O `spring-versioned-authz` avalia uma permissão a partir do snapshot de um usuário em um tenant. O snapshot é armazenado em cache local sob uma chave que inclui a versão de permissões do tenant. Quando a versão muda, uma nova chave de cache é utilizada; entradas antigas deixam naturalmente de participar das decisões de autorização.

```mermaid
flowchart LR
    S[Fonte da verdade] --> R[(Snapshots Redis e versão do tenant)]
    S --> E[PermissionVersionChanged]
    E --> Q[(RabbitMQ)]
    R --> A[Serviço A]
    R --> B[Serviço B]
    Q --> A
    Q --> B
    A --> AC[Provider de versão + cache L1 + AuthorizationService]
    B --> BC[Provider de versão + cache L1 + AuthorizationService]
```

## Como funciona

Para `can(UUID userId, UUID tenantId, String permission)` ou `decide(...)`:

1. `AuthorizationService` verifica `AuthorizationBypassPolicy`.
2. Se houver bypass, retorna uma decisão permitida com origem `BYPASS`.
3. Caso contrário, `TenantPermissionVersionProvider` resolve a versão do tenant a partir do cache local de versões e a atualiza no Redis quando necessário.
4. O `PermissionCache` L1 é consultado com `(tenantId, userId, version)`.
5. Em caso de miss, `PermissionSnapshotProvider` delega para `PermissionSnapshotLoader`.
6. A permissão é avaliada em relação ao `PermissionSet` resultante.
7. O serviço retorna um booleano ou uma `AuthorizationDecision`.

## Início rápido

Compile e instale o código-fonte atual localmente:

```bash
./mvnw install
```

Em seguida, use as coordenadas declaradas por este projeto:

```xml
<dependency>
    <groupId>io.foco.versionedauthz</groupId>
    <artifactId>spring-versioned-authz</artifactId>
    <version>1.2.4</version>
</dependency>
```

O projeto tem como alvo Java 21 e usa Spring Boot 4.0.1 como parent.

Configure o Redis para o Spring Data Redis de modo que um `StringRedisTemplate` esteja disponível. O Redis é necessário para o provider interno de versão do tenant; um loader de snapshot customizado não remove esse requisito.

## Formato padrão de snapshot no Redis

Quando existe um `StringRedisTemplate` e a aplicação não define um `PermissionSnapshotLoader`, a auto-configuração cria `RedisPermissionSnapshotLoader`.

Para o prefixo `authz` (o padrão), as roles do usuário são armazenadas em um conjunto Redis:

```text
authz:tenant:{tenantId}:user:{userId}:roles
```

Cada role possui um conjunto de permissões:

```text
authz:tenant:{tenantId}:role:{roleId}:perms
```

O loader une as permissões de todas as roles e remove duplicatas. Um conjunto de roles ou permissões ausente produz uma contribuição vazia.

```bash
TENANT=11111111-1111-1111-1111-111111111111
USER=22222222-2222-2222-2222-222222222222

SADD "authz:tenant:${TENANT}:user:${USER}:roles" admin viewer
SADD "authz:tenant:${TENANT}:role:admin:perms" ORDER_READ ORDER_APPROVE
SADD "authz:tenant:${TENANT}:role:viewer:perms" ORDER_READ
SET "authz:tenant:${TENANT}:version" 1
```

## Autorização

O bean de autorização configurado automaticamente se chama `authz`.

```java
@PreAuthorize("@authz.can(#userId, #tenantId, 'ORDER_READ')")
public Order getOrder(UUID userId, UUID tenantId) {
    // ...
}
```

Use `can(...)` quando apenas o resultado de permitir/negar for necessário.

## Decisões detalhadas

Use `decide(...)` para diagnósticos, testes ou APIs administrativas:

```java
AuthorizationDecision decision = authz.decide(userId, tenantId, "ORDER_APPROVE");

boolean allowed = decision.allowed();
long version = decision.version();
CacheSource source = decision.source();
AuthorizationDecisionReason reason = decision.reason();
```

Os valores de `CacheSource` são `BYPASS`, `L1_HIT` e `L1_MISS`. Os valores de `AuthorizationDecisionReason` são `BYPASS_POLICY_ALLOWED`, `PERMISSION_GRANTED` e `PERMISSION_NOT_FOUND`.

## Loaders customizados

As aplicações podem substituir o formato padrão de snapshot Redis definindo a SPI existente:

```java
@Bean
PermissionSnapshotLoader permissionSnapshotLoader() {
    return (userId, tenantId) -> new PermissionSet(Set.of("ORDER_READ"));
}
```

Quando este bean está presente, `RedisPermissionSnapshotLoader` recua. O loader customizado ainda é chamado por meio de `PermissionSnapshotProvider`.

## Políticas de bypass

A `AuthorizationBypassPolicy` padrão sempre retorna `false`. Uma aplicação pode fornecer sua própria política:

```java
@Bean
AuthorizationBypassPolicy authorizationBypassPolicy() {
    return userId -> trustedAutomationUsers.contains(userId);
}
```

O starter não acessa `SecurityContextHolder`; resolver o principal atual da aplicação, se necessário, é responsabilidade da aplicação consumidora.

## Invalidação via RabbitMQ

RabbitMQ é opcional. A infraestrutura Rabbit é criada somente quando:

- `authz.rabbit.enabled=true` (o padrão); e
- existe um bean Spring AMQP `ConnectionFactory`.

O listener também é criado somente quando `authz.rabbit.queue` está configurado. Ele consome este payload:

```json
{
  "tenantId": "11111111-1111-1111-1111-111111111111",
  "version": 12
}
```

Este payload é `PermissionVersionChanged(UUID tenantId, long version)`.

```text
eventVersion > localVersion   -> apply version and invalidate that tenant's L1 entries
eventVersion <= localVersion  -> ignore
```

Isso protege o listener contra entregas duplicadas e fora de ordem. Não fornece entrega exatamente uma vez.

## Observabilidade

### Logs

```yaml
authz:
  observability:
    log-decisions: true
    log-events: true
```

Logs de decisão:

```text
authz decision userId=... tenantId=... permission=ORDER_READ allowed=true version=7 source=L1_HIT reason=PERMISSION_GRANTED
```

Logs de eventos de versão:

```text
permission version event tenantId=... eventVersion=12 localVersion=11 outcome=APPLIED
```

### Métricas

Com `authz.observability.metrics-enabled=true` e um bean `MeterRegistry`, o starter registra contadores Micrometer. A aplicação seleciona e configura qualquer exportador, como Prometheus, Datadog ou OTLP.

| Métrica | Tags | Significado |
| --- | --- | --- |
| `authz.decisions` | `result=allowed|denied`, `source=hit|miss|bypass` | Decisões de autorização |
| `authz.events` | `outcome=applied|ignored` | Eventos de versão de permissões observados pelo listener |
| `authz.cache.invalidations` | nenhuma | Invalidações do L1 do tenant causadas por eventos aplicados |

`userId`, `tenantId`, `permission`, versões e IDs de roles intencionalmente não são tags de métricas. São valores de alta cardinalidade e pertencem aos logs, não a labels no estilo Prometheus.

## Configuração

| Propriedade | Padrão | Descrição |
| --- | --- | --- |
| `authz.cache.l1-ttl` | `10m` | Expiração após escrita do cache local de permissões Caffeine |
| `authz.cache.version-refresh-interval` | `30s` | Intervalo antes de atualizar no Redis uma versão de tenant em cache |
| `authz.redis.key-prefix` | `authz` | Prefixo para as chaves Redis de snapshot e versão do tenant |
| `authz.rabbit.enabled` | `true` | Habilita a infraestrutura RabbitMQ quando há uma `ConnectionFactory` disponível |
| `authz.rabbit.exchange` | `authz.events` | Nome do topic exchange durável |
| `authz.rabbit.queue` | não definido | Nome da fila; necessário para criar listener, fila e binding |
| `authz.rabbit.routing-key` | `authz.#` | Routing key do binding quando uma fila está configurada |
| `authz.observability.log-decisions` | `false` | Emite logs de decisão de autorização em INFO |
| `authz.observability.log-events` | `false` | Emite logs de eventos de versão de permissões em INFO |
| `authz.observability.metrics-enabled` | `false` | Habilita métricas quando há um `MeterRegistry` disponível |

```yaml
authz:
  cache:
    l1-ttl: 10m
    version-refresh-interval: 30s
  redis:
    key-prefix: authz
  rabbit:
    enabled: true
    exchange: authz.events
    queue: orders-service.authz
    routing-key: authz.#
  observability:
    log-decisions: false
    log-events: false
    metrics-enabled: true
```

## Modelo de consistência

A autorização é eventualmente consistente. Um evento de versão RabbitMQ aplicado faz com que um serviço use rapidamente uma nova chave de cache. Se um serviço perder um evento, a próxima atualização de versão Redis configurada pode descobrir a versão mais recente do tenant; com a configuração padrão, essa atualização é tentada após 30 segundos do carregamento da versão local.

Isso não é revogação imediata com consistência forte. O starter não publica eventos nem atualiza snapshots. A publicação confiável de alterações de versão de permissões é responsabilidade da aplicação de fonte da verdade; um produtor pode optar por usar uma transactional outbox, mas este starter não a implementa.

## Cenários de falha

<details>
<summary>O que acontece se um evento for entregue duas vezes?</summary>

O primeiro evento pode ser aplicado se sua versão for mais nova. O duplicado tem `eventVersion <= localVersion` e é ignorado sem outra invalidação.
</details>

<details>
<summary>O que acontece se eventos chegarem fora de ordem?</summary>

Apenas uma versão maior que a versão conhecida localmente é aplicada. Eventos antigos não podem mover a versão local para trás.
</details>

<details>
<summary>O que acontece se um serviço perder um evento?</summary>

Quando o provider de versão do tenant atualizar novamente a partir do Redis, poderá observar a versão mais recente e as decisões subsequentes usarão uma nova chave de cache L1. Isso depende de o Redis conter a versão atual e não garante uma atualização imediata.
</details>

<details>
<summary>O que acontece se o Redis estiver indisponível?</summary>

Quando uma leitura Redis é necessária para uma versão de tenant ou snapshot padrão, a exceção Redis é propagada. O starter não possui retry, snapshot de fallback ou comportamento fail-open.
</details>

<details>
<summary>O que acontece se eu não quiser o schema padrão de snapshot Redis?</summary>

Forneça um bean `PermissionSnapshotLoader`. Ele substitui `RedisPermissionSnapshotLoader`, enquanto a resolução da versão do tenant continua usando Redis.
</details>

## Arquitetura

```mermaid
flowchart TD
    AS[AuthorizationService] --> TVP[TenantPermissionVersionProvider]
    AS --> PC[PermissionCache]
    AS --> PSP[PermissionSnapshotProvider]
    PSP --> PSL[PermissionSnapshotLoader]
    PSL -. default .-> RPSL[RedisPermissionSnapshotLoader]
    PVCL[PermissionVersionChangedListener] --> TVP
    PVCL --> PC
    AS --> AM[AuthzMetrics]
    PVCL --> AM
```

## Trade-offs

| Abordagem | Latência e acoplamento | Comportamento de revogação | Custo operacional |
| --- | --- | --- | --- |
| Chamada ao serviço de identidade por requisição | Uma chamada remota faz parte de cada decisão | Pode refletir mudanças imediatamente, mas torna a autorização dependente da disponibilidade e latência da fonte | Pouca complexidade de cache, maior acoplamento entre serviços |
| Snapshot Redis por decisão | Cada decisão depende de uma leitura remota no Redis | Reflete o snapshot disponível no Redis | Mais operações Redis no caminho crítico |
| Apenas cache local | Caminho de leitura muito rápido após aquecimento | Pode permanecer desatualizado sem uma estratégia adicional de invalidação ou versionamento | Simples de operar, mas com controle fraco sobre revogações |
| Cache L1 versionado + eventos + refresh periódico | Caminho de decisão permanece local após aquecimento | Eventos aceleram a convergência; o refresh periódico da versão recupera mudanças não observadas pelo consumidor | Exige versionamento no Redis e, opcionalmente, mensageria |

## Limitações

- A autorização é eventualmente consistente; a revogação imediata não é garantida.
- A autorização é baseada em strings de permissão associadas a usuário e tenant. Não é um mecanismo de políticas por recurso.
- Redis é necessário para a resolução de versão do tenant, inclusive quando um `PermissionSnapshotLoader` customizado é fornecido.
- O loader padrão de snapshots Redis espera o schema Redis `SET` documentado.
- A invalidação RabbitMQ é opcional e requer uma `ConnectionFactory` e uma fila de consumo configurada.
- Atualizar a fonte da verdade de autorização, avançar versões de permissões e publicar confiavelmente eventos de mudança de versão estão fora do escopo do starter.
- O starter não implementa retry em nível de aplicação nem circuit breaking para operações Redis.
- As semânticas de entrega e retry do RabbitMQ são responsabilidade do broker e da infraestrutura de listener configurada; o starter não fornece uma topologia própria de retry.

## Testes

Execute a suíte com:

```bash
./mvnw test
```

No Windows:

```powershell
.\mvnw.cmd test
```

A suíte cobre decisões de autorização, bypass, comportamento de hit/miss L1, carregamento de snapshot Redis, atualização de versão do tenant, tratamento monotônico de eventos, invalidação local ao tenant, bootstrap Rabbit opcional, logs, métricas e customização de loader/política.
