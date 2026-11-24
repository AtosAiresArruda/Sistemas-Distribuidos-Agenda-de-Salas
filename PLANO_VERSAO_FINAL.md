# Plano de trabalho — Versão final (reservas)

Protocolo de referência: **v2.9.2** (`asyncapi.yaml`, 19/11/2026). A 2.9.2 só corrige texto (regra 2.9 × 9.10), sem
regra nova; o que já está implementado (2.9.1) continua valendo. Plano montado em 2026-11-24, branch `dev`.

## 1. Situação de partida

| Já existe | Falta |
|---|---|
| CRUD de usuário, login/logout, admin (`admin_*`), CRUD de sala, `list_reservations` (só leitura), tabela `reservas`, validação pela tabela de aulas (`comum/Horarios`), agenda do `read_room`, GUI do cliente e do servidor. | `check_availability`, `create_reservation`, `read_reservation`, `update_reservation`, `delete_reservation` (hoje respondem "Operacao desconhecida"); lock por sala; coluna `created_at` nas reservas; aba de reservas no cliente; lista de usuários logados sempre atualizada no servidor. |

## 2. Mapeamento funcionalidade → protocolo

| Item | Funcionalidade | Mensagens | Regras do protocolo envolvidas |
|---|---|---|---|
| a | GUI do cliente | todas | já existe; ganha a aba **Reservas** |
| b / j | UC verifica a disponibilidade de uma sala (sala, dia e horários vagos) | `check_availability` (período) e `read_room` com `date` (agenda: horários livres) e `list_rooms` com o trio (`available`) | 5.2, 8.3, 8.4, 8.5, 9.2, 9.4, 9.11; ordem da seção 4 |
| c / k | UC recupera suas reservas (por ID): salas, dias e horários | `list_reservations` (`scope` `mine`) e `read_reservation` (`reservation_id`) | 2.14, 3.14 (`all` só admin), 9.12; `read_reservation`: dono ou admin, 404 antes do 403 |
| d / l | UC faz reserva: sala, dia, faixa de horário, tópico, participantes | `create_reservation` → 201 + `reservation_id` | 5.1, 5.3, 5.4, 8.3, 8.4, 9.2, 9.3; ordem 400 → 401 → 404 → 400 (participants > capacity) → 409 inactive → 409 fora do funcionamento → 409 período |
| e / m | UC atualiza reserva (horário, tópico, participantes) ou libera a sala | `update_reservation`; liberar = `delete_reservation` ("Libera a sala imediatamente") | 2.11, 2.13, 2.15, 9.3, 9.5, 9.9, 9.10, seção 4 passos 2–9, lock 5.1 |
| f | UC cancela reserva ativa | `delete_reservation` | 9.1 (ativa = `date`+`end_time` no futuro), 409 "Reserva ja encerrada", admin cancela de terceiros (3.14) |
| g | GUI do servidor | — | já existe |
| h | Servidor mostra usuários logados, sempre atualizado | (interno) listas de tokens (3.14) | painel na aba principal atualizado a cada login/logout/queda/expiração |
| i | Servidor evita reserva duplicada simultânea | `create_reservation`, `update_reservation` | 5.1 (lock por `room_id`), 5.3, 5.5 (`update_room`/`delete_room` no mesmo lock) |

### Contrato de cada operação nova (servidor)

| Operação | Campos da requisição | 200/201 | Erros (status · message) |
|---|---|---|---|
| `check_availability` | `token`, `room_id`, `date`, `start_time`, `end_time` (todos obrigatórios) | 200 "Consulta realizada com sucesso" + `room_id`, `date`, `start_time`, `end_time`, `available` | 400 "Dados em formato invalido" · 401 "Token invalido ou expirado" · 404 "Sala nao encontrada" |
| `create_reservation` | `token`, `room_id`, `date`, `start_time`, `end_time`, `topic`, `participants` | 201 "Reserva realizada com sucesso" + `reservation_id` | 400 "Dados da reserva em formato invalido" · 401 · 404 "Sala nao encontrada" · 409 "Sala indisponivel para reserva" / "Horario fora do funcionamento da sala" / "Sala ja reservada no periodo solicitado" |
| `read_reservation` | `token`, `reservation_id` | 200 "Consulta realizada com sucesso" + `reservation_id`, `room_id`, `name`, `user`, `date`, `start_time`, `end_time`, `topic`, `participants`, `created_at` | 400 "Dados em formato invalido" · 401 · 404 "Reserva nao encontrada" · 403 "Permissao insuficiente" |
| `update_reservation` | `token`, `reservation_id`, `start_time`, `end_time`, `topic`, `participants` (obrigatórios, `""` = manter); `room_id`/`date` proibidos | 200 "Reserva atualizada com sucesso" | 400 "Dados da reserva em formato invalido" / "Nenhum dado para atualizar" · 401 · 404 "Reserva nao encontrada" · 403 "Permissao insuficiente" (inclusive admin em reserva alheia) · 409 "Reserva ja encerrada" / "Sala indisponivel para reserva" / "Horario fora do funcionamento da sala" / "Sala ja reservada no periodo solicitado" |
| `delete_reservation` | `token`, `reservation_id` | 200 "Reserva cancelada com sucesso" | 400 "Dados em formato invalido" · 401 · 404 "Reserva nao encontrada" · 403 "Permissao insuficiente" · 409 "Reserva ja encerrada" |

Formatos (dicionário): `room_id`/`reservation_id` `^[0-9]{1,10}$`; `date` regex + data existente; `start_time` só
inícios de aula, `end_time` só fins de aula; `topic` `^[A-Za-z0-9 ,.-]{1,60}$`; `participants` `^[1-9][0-9]{0,3}$`.

### Ordem de validação aplicada (seção 4)

- **`create_reservation`**: formato (inclui data existente, `end_time` ≤ `start_time`, início no passado) → 401 →
  404 sala → 400 `participants` > `capacity` → 409 inactive → 409 fora do funcionamento → 409 período ocupado → grava.
  Do 404 em diante, tudo sob o lock da sala.
- **`update_reservation`**: chave `room_id`/`date` presente, formato, `end_time` ≤ `start_time` quando os dois vêm,
  e por último "Nenhum dado para atualizar" → 401 → 404 → 403 (não é o dono, inclusive admin) → 409 encerrada →
  400 do registro (`participants` > `capacity`; horário resultante com fim ≤ início; `start_time` novo no passado) →
  409 inactive (só se mudou horário) → 409 fora do funcionamento (só se mudou horário) → 409 período (ignorando a
  própria reserva) → grava. Do 404 em diante, sob o lock da sala da reserva.
- **`delete_reservation`**: formato → 401 → 404 → 403 (nem dono nem admin) → 409 encerrada → apaga (lock da sala).
- **`read_reservation`**: formato → 401 → 404 → 403.
- **`check_availability`**: formato (inclui fim ≤ início) → 401 → 404 → `available` (inactive, fora do
  funcionamento ou conflito = `"false"`).

## 3. Tarefas

### Servidor
1. `BancoDados`: coluna `created_at` em `reservas` (com migração de bancos antigos); `criarReserva`,
   `buscarReserva`, `atualizarReserva`, `apagarReserva`, `conflito(sala, data, inicio, fim, ignorarId)`.
2. `LocksSalas` (novo): um `ReentrantLock` por `room_id`. Usado em `create_reservation`, `update_reservation`,
   `delete_reservation`, `update_room` e `delete_room` (regras 5.1, 5.5).
3. `TratadorCliente`: as cinco operações acima, na ordem da seção 4.
4. `ServidorApp`: painel **Usuários logados** na aba Servidor (user, email, perfil, último uso), atualizado na hora
   por evento das listas de tokens (login, logout, queda de conexão, remoção, promoção) e por um relógio de 5 s para
   pegar expirações.

### Cliente (GUI)
5. Aba **Reservas** para qualquer usuário logado (comum e admin), com:
   - salas (`list_rooms` com filtros; clique escolhe a sala);
   - disponibilidade: `read_room` com data (agenda: horários livres/ocupados) e `check_availability` do período;
   - nova reserva (`create_reservation`), guardando o `reservation_id` do 201;
   - minhas reservas (`list_reservations` `scope` `mine`, filtros opcionais) e ler por ID (`read_reservation`);
   - atualizar (`update_reservation`, `""` = manter, sem `room_id`/`date`);
   - cancelar / liberar a sala (`delete_reservation`).
6. Validação antes de enviar (`ValidacaoSala`: `topic`, `participants`, `reservation_id`).

### Testes e documentação
7. `ReservasTest` (servidor real): fluxo de cada operação, todos os erros com a message exata, ordem de validação,
   corrida de 2+ clientes reservando a mesma sala (um 201, os outros 409).
8. Rodar a suíte inteira; atualizar `CLAUDE.md` e `README.md`.

## 4. Revisão do plano

Conferência item a item contra a lista da versão final e o protocolo:

| Requisito | Coberto por | OK |
|---|---|---|
| a) GUI cliente | aba Reservas (tarefa 5) | ✔ |
| b) UC verifica disponibilidade: sala, dia, horários vagos | `read_room`+`date` mostra cada horário livre; `check_availability` para o período; `list_rooms` com trio | ✔ |
| c) UC recupera suas reservas (por ID) | `list_reservations` mine + `read_reservation` | ✔ |
| d) UC faz reserva com sala, dia, faixa, tópico, participantes | `create_reservation` | ✔ |
| e) UC atualiza reserva ou libera a sala | `update_reservation` + botão "Liberar sala" (`delete_reservation`) | ✔ |
| f) UC cancela reserva ativa | `delete_reservation` (409 se encerrada) | ✔ |
| g) GUI servidor | existente | ✔ |
| h) Lista de usuários logados sempre atualizada | tarefa 4 | ✔ |
| i) Reserva duplicada simultânea | tarefa 2 + teste de corrida | ✔ |
| j–m) servidor das operações b–e | tarefa 3 | ✔ |

Conferência do protocolo (seções 1–9 e as 5 mensagens novas):

- 1.x transporte e 4.1 linhas inválidas: já implementados; as ops novas entram no `switch` e deixam de dar
  "Operacao desconhecida".
- 2.10 (null/tipo errado → 400, inclusive opcionais), 2.11/2.13 (`""` = manter; tudo vazio → 400 "Nenhum dado
  para atualizar", só depois dos outros 400), 2.15 (valor igual conta como alteração): cobertos no `update_reservation`.
- 2.9 + 9.10: `room_id`/`date` no `update_reservation` → 400 (presença da chave, como `email` no `update_user`).
- 3.3: toda requisição que passa do 401 renova o token — já feito em `sessao()`.
- 3.8: o dono é identificado pelo token; o cliente nunca manda `user`.
- 3.13: remover conta apaga reservas — já feito; 9.8: `delete_room` apaga reservas encerradas — já feito.
- 3.14: admin lê e cancela reservas de terceiros, não altera (9.9).
- 5.1–5.5: lock por sala (tarefa 2); encostar não é conflito (`novo_inicio < fim` e `novo_fim > inicio`).
- 8.3/8.4: início e fim de aula; aulas ocupadas atravessando intervalo; domingo nunca funciona.
- 9.1/9.3/9.4: ativa = fim no futuro; passado = `date`+`start_time` (só criação e alteração); consultas aceitam passado.
- 9.5: sala inactive bloqueia só mudança de horário no update.
- 9.11/9.12: fim ≤ início nas consultas → 400; filtro de sala inexistente → 200 vazio (já feito).
- `created_at` (`AAAA-MM-DD HH:MM:SS`, hora local do servidor) só no `read_reservation`; `list_reservations`
  não o devolve (schema `Reserva`).

Pontos que o protocolo não define e foram decididos no plano (sem impacto no formato das mensagens):
- O console (`Cliente.java`, EP-1) continua só com o CRUD de usuário + JSON manual; a versão final usa a GUI.
- No `update_reservation`, "fora do funcionamento" e "período ocupado" só são checados quando `start_time` ou
  `end_time` vêm preenchidos (mudar só `topic`/`participants` não reavalia o horário, como a 9.5 faz com a sala
  inactive).
- `list_reservations` continua devolvendo reservas ativas e encerradas (o protocolo não filtra).

## 5. Execução (2026-11-24)

| Tarefa | Arquivos | Situação |
|---|---|---|
| 1. Banco | `BancoDados` (`created_at` + migração, `criarReserva`, `buscarReserva`, `atualizarReserva`, `apagarReserva`, `conflito`, `usuariosLogados`), `ListasTokens` (aviso de mudança) | feito |
| 2. Lock por sala | `LocksSalas` (novo); usado em `create/update/delete_reservation`, `update_room`, `delete_room` | feito |
| 3. Operações | `TratadorCliente`: `check_availability`, `create_reservation`, `read_reservation`, `update_reservation`, `delete_reservation` | feito |
| 4. Usuários logados | `ServidorApp`: painel "Usuarios logados" na aba Servidor (evento + relógio de 5 s) | feito |
| 5–6. Cliente | `ClienteApp`: aba Reservas; `ValidacaoSala`: `reservationId`, `topic`, `participants` | feito |
| 7. Testes | `ReservasTest` (11), `ClienteGuiTest.itensBaF_usuarioComumReservaConsultaAtualizaECancela`, `ServidorGuiTest` (item h); `ServidorTest` passou a esperar as threads do servidor antes de apagar a pasta temporária (corrida intermitente do próprio teste); `ClienteApp` conta as requisições pendentes (o cliente só fica livre quando a operação e as recargas automáticas terminam) | feito |

Resultado: `mvn test -Dgui=true` → 94 testes, 0 falhas.

Como rodar:

```bash
mvn test
```

```bash
mvn test -Dgui=true -Dtest='ClienteGuiTest,ServidorGuiTest'
```
