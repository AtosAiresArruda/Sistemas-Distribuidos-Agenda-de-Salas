package br.edu.utfpr.sd.servidor;

import static br.edu.utfpr.sd.servidor.ServidorDeTeste.assertResposta;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import br.edu.utfpr.sd.comum.ConexaoJson;
import br.edu.utfpr.sd.comum.Horarios;
import br.edu.utfpr.sd.comum.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * EP-3 (versao final) contra o protocolo 2.11: itens b-f do cliente e h-m do servidor, pelo fluxo principal e pelos
 * fluxos secundarios (cliente que erra: role falsificado, JSON fora do formato, conexao cortada, logins repetidos,
 * reservas duplicadas) e testes de fronteira das regras de negocio.
 */
class Ep3Test {

    private static final String TOKEN_FALSO = "c0fc3c713f09a43384ac08f7d91fca430dcbc6466fff9284ce4571bdc2c8f9f9";
    private static final String DADOS = "Dados em formato invalido";
    private static final String DADOS_RESERVA = "Dados da reserva em formato invalido";
    private static final String FILTROS = "Filtros em formato invalido";
    private static final String CONSULTA = "Consulta realizada com sucesso";
    private static final String CRIADA = "Reserva realizada com sucesso";
    private static final String ATUALIZADA = "Reserva atualizada com sucesso";
    private static final String CANCELADA = "Reserva cancelada com sucesso";
    private static final String PERMISSAO = "Permissao insuficiente";
    private static final String NADA = "Nenhum dado para atualizar";
    private static final String RESERVA_NAO_ENCONTRADA = "Reserva nao encontrada";
    private static final String SALA_NAO_ENCONTRADA = "Sala nao encontrada";
    private static final String OCUPADO = "Sala ja reservada no periodo solicitado";
    private static final String INDISPONIVEL = "Sala indisponivel para reserva";
    private static final String FORA = "Horario fora do funcionamento da sala";
    private static final String SESSAO_ATIVA = "Usuario ja possui sessao ativa";

    // 2099-01-10 e um sabado (7); 2099-01-17, o sabado seguinte; 2099-01-12, segunda (2)
    private static final String SABADO = "2099-01-10";
    private static final String OUTRO_SABADO = "2099-01-17";
    private static final String SEGUNDA = "2099-01-12";

    @TempDir
    Path pasta;

    private ServidorDeTeste servidor;
    private ServidorDeTeste.Cliente admin;
    private ServidorDeTeste.Cliente joao;
    private ServidorDeTeste.Cliente maria;
    private String tokenAdmin;
    private String tokenJoao;
    private String tokenMaria;

    /**
     * Sala 1 "Sala B12": sabado M1-M4 e T1-T3, capacidade 10.
     * Sala 2 "Lab B204": sabado M1-M4 e T1-T3, capacidade 4.
     * Sala 3 "Auditorio": so segunda de manha (2M1-2M6), capacidade 50.
     */
    @BeforeEach
    void iniciar() throws Exception {
        servidor = new ServidorDeTeste(pasta);
        admin = servidor.conectar();
        joao = servidor.conectar();
        maria = servidor.conectar();
        tokenAdmin = admin.logarAdmin();
        tokenJoao = joao.cadastrarELogar("joao");
        tokenMaria = maria.cadastrarELogar("maria");
        String sabado = "[\"7M1\",\"7M2\",\"7M3\",\"7M4\",\"7T1\",\"7T2\",\"7T3\"]";
        criarSala("Sala B12", "10", sabado);
        criarSala("Lab B204", "4", sabado);
        criarSala("Auditorio", "50", "[\"2M1\",\"2M2\",\"2M3\",\"2M4\",\"2M5\",\"2M6\"]");
    }

    @AfterEach
    void encerrar() throws Exception {
        admin.close();
        joao.close();
        maria.close();
        servidor.close();
    }

    // ================================================================== fluxo principal (b-f, j-m)

    /** Itens b/j, c/k, d/l, e/m e f, na ordem em que o usuario comum usa a aba Reservas. */
    @Test
    void fluxoPrincipalDoUsuarioComum() throws Exception {
        // b/j) disponibilidade: o dia inteiro de todas as salas numa requisicao (v2.11), depois o periodo
        JsonObject dia = joao.enviar(linha("read_room", "token", tokenJoao, "date", SABADO));
        assertResposta(dia, "read_room_response", "200", CONSULTA);
        assertEquals("3", dia.get("count").getAsString());
        assertEquals(SABADO, dia.get("date").getAsString());
        assertEquals(7, sala(dia, "1").getAsJsonArray("agenda").size());
        assertEquals(0, sala(dia, "3").getAsJsonArray("agenda").size(), "auditorio nao funciona no sabado");
        assertEquals("true", joao.enviar(checar(tokenJoao, "1", SABADO, "13:00", "14:40")).get("available")
                .getAsString());
        JsonObject livres = joao.enviar(linha("list_rooms", "token", tokenJoao, "date", SABADO, "start_time", "13:00",
                "end_time", "14:40", "min_capacity", "6"));
        // Capacidade >= 6: Sala B12 (livre) e Auditorio (nao funciona no sabado -> false); Lab B204 fica de fora
        assertEquals("2", livres.get("count").getAsString());
        assertEquals("true", sala(livres, "1").get("available").getAsString());
        assertEquals("false", sala(livres, "3").get("available").getAsString());

        // d/l) reserva: sala, dia, faixa de horario, topico e participantes
        JsonObject criada = joao.enviar(criar(tokenJoao, "1", SABADO, "13:00", "14:40", "Reuniao de projeto", "6"));
        assertResposta(criada, "create_reservation_response", "201", CRIADA);
        String id = criada.get("reservation_id").getAsString();

        // c/k) minhas reservas e a reserva por ID
        JsonObject minhas = joao.enviar(linha("list_reservations", "token", tokenJoao, "scope", "mine"));
        assertEquals("1", minhas.get("count").getAsString());
        JsonObject lida = joao.enviar(ler(tokenJoao, id));
        assertResposta(lida, "read_reservation_response", "200", CONSULTA);
        assertEquals("Sala B12", lida.get("name").getAsString());
        assertEquals("13:00", lida.get("start_time").getAsString());
        assertEquals("14:40", lida.get("end_time").getAsString());

        // e/m) atualiza tudo numa requisicao so: sala, dia, horario, topico e participantes (v2.10)
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "2", OUTRO_SABADO, "07:30", "09:10", "Revisao", "4")),
                "update_reservation_response", "200", ATUALIZADA);
        lida = joao.enviar(ler(tokenJoao, id));
        assertEquals("2", lida.get("room_id").getAsString());
        assertEquals("Lab B204", lida.get("name").getAsString());
        assertEquals(OUTRO_SABADO, lida.get("date").getAsString());
        assertEquals("07:30", lida.get("start_time").getAsString());
        assertEquals("09:10", lida.get("end_time").getAsString());
        assertEquals("Revisao", lida.get("topic").getAsString());
        assertEquals("4", lida.get("participants").getAsString());
        // O horario antigo foi liberado na mesma operacao (5.6)
        assertEquals("true", joao.enviar(checar(tokenJoao, "1", SABADO, "13:00", "14:40")).get("available")
                .getAsString());
        assertEquals("false", joao.enviar(checar(tokenJoao, "2", OUTRO_SABADO, "07:30", "09:10")).get("available")
                .getAsString());

        // e/m) "UC libera a sala": encurtar a reserva libera o resto do horario
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", "", "", "08:20", "", "")),
                "update_reservation_response", "200", ATUALIZADA);
        assertEquals("true", joao.enviar(checar(tokenJoao, "2", OUTRO_SABADO, "08:20", "09:10")).get("available")
                .getAsString());

        // f) cancela a reserva ativa
        assertResposta(joao.enviar(apagar(tokenJoao, id)), "delete_reservation_response", "200", CANCELADA);
        assertEquals("0", joao.enviar(linha("list_reservations", "token", tokenJoao)).get("count").getAsString());
    }

    // ================================================================== regra 9.16 (v2.11): read_room sem room_id

    @Test
    void readRoomSemRoomIdLeTodasAsSalas() throws Exception {
        String op = "read_room_response";
        JsonObject todas = joao.enviar(linha("read_room", "token", tokenJoao));
        assertResposta(todas, op, "200", CONSULTA);
        assertEquals("3", todas.get("count").getAsString());
        assertFalse(todas.has("room_id"), "sem room_id na requisicao, a resposta nao traz room_id solto");
        assertFalse(todas.has("date"));
        JsonArray rooms = todas.getAsJsonArray("rooms");
        // Mesma ordem e mesmos campos do list_rooms; sem date, nenhuma agenda
        JsonArray lista = joao.enviar(linha("list_rooms", "token", tokenJoao)).getAsJsonArray("rooms");
        assertEquals(lista, rooms);
        for (JsonElement s : rooms) {
            assertFalse(s.getAsJsonObject().has("agenda"));
            assertFalse(s.getAsJsonObject().has("available"));
        }

        // Com date: cada sala com a sua agenda, igual a do read_room com room_id
        joao.enviar(criar(tokenJoao, "1", SABADO, "13:00", "13:50", "Aula", "2"));
        JsonObject comData = maria.enviar(linha("read_room", "token", tokenMaria, "date", SABADO));
        JsonObject umaSo = maria.enviar(linha("read_room", "token", tokenMaria, "room_id", "1", "date", SABADO));
        assertEquals(umaSo.getAsJsonArray("agenda"), sala(comData, "1").getAsJsonArray("agenda"));
        JsonObject t1 = sala(comData, "1").getAsJsonArray("agenda").get(4).getAsJsonObject();
        assertEquals("7T1", t1.get("slot").getAsString());
        assertEquals("indisponivel", t1.get("slot_status").getAsString());
        assertEquals("joao", t1.get("user").getAsString());
        assertFalse(t1.has("reservation_id"), "reservation_id so vai para o dono e o admin (8.5)");
        // O dono ve o reservation_id na agenda de todas as salas
        JsonObject doDono = joao.enviar(linha("read_room", "token", tokenJoao, "date", SABADO));
        assertTrue(sala(doDono, "1").getAsJsonArray("agenda").get(4).getAsJsonObject().has("reservation_id"));

        // Sem salas: 200 com count 0 e nunca 404
        for (String s : List.of("1", "2", "3")) {
            admin.enviar(linha("delete_reservation", "token", tokenAdmin, "reservation_id", "1"));
            admin.enviar(linha("delete_room", "token", tokenAdmin, "room_id", s));
        }
        JsonObject vazia = joao.enviar(linha("read_room", "token", tokenJoao));
        assertResposta(vazia, op, "200", CONSULTA);
        assertEquals("0", vazia.get("count").getAsString());
        assertEquals(0, vazia.getAsJsonArray("rooms").size());
    }

    @Test
    void readRoomComRoomIdEnviadoContinuaValidado() throws Exception {
        String op = "read_room_response";
        // room_id enviado fora do formato continua 400 (9.16); "" e null tambem (2.14)
        assertResposta(joao.enviar(linha("read_room", "token", tokenJoao, "room_id", "")), op, "400", DADOS);
        assertResposta(joao.enviar("{\"op\":\"read_room\",\"token\":\"" + tokenJoao + "\",\"room_id\":null}"),
                op, "400", DADOS);
        assertResposta(joao.enviar("{\"op\":\"read_room\",\"token\":\"" + tokenJoao + "\",\"room_id\":1}"),
                op, "400", DADOS);
        assertResposta(joao.enviar(linha("read_room", "token", tokenJoao, "date", "")), op, "400", DADOS);
        assertResposta(joao.enviar(linha("read_room", "token", tokenJoao, "date", "2099-02-30")), op, "400", DADOS);
        assertResposta(joao.enviar(linha("read_room", "token", TOKEN_FALSO)), op, "401", "Token invalido ou expirado");
        assertResposta(joao.enviar(linha("read_room", "token", tokenJoao, "room_id", "99")),
                op, "404", SALA_NAO_ENCONTRADA);
    }

    // ================================================================== regras 9.10, 9.13, 9.14 e 5.6 (v2.10)

    @Test
    void updateReservationTrocaDeSalaEDeDia() throws Exception {
        String op = "update_reservation_response";
        String id = criarOk(joao, tokenJoao, "1", SABADO, "13:00", "14:40", "6");

        // "" e ausente = nao alterar: com o resto vazio, nada para atualizar
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", "", "", "", "", "")), op, "400", NADA);
        // Troca so o dia (exemplo do protocolo)
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", OUTRO_SABADO, "", "", "", "")), op, "200", ATUALIZADA);
        assertEquals(OUTRO_SABADO, joao.enviar(ler(tokenJoao, id)).get("date").getAsString());
        // Volta, com a sala igual a atual: valor igual conta como alteracao (2.15)
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "1", SABADO, "", "", "", "")), op, "200", ATUALIZADA);

        // 404 da sala de destino depois do 404 da reserva e antes do 403 de dono (secao 4)
        assertResposta(joao.enviar(atualizar(tokenJoao, "99", "98", "", "", "", "", "")),
                op, "404", RESERVA_NAO_ENCONTRADA);
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "99", "", "", "", "", "")), op, "404", SALA_NAO_ENCONTRADA);
        assertResposta(maria.enviar(atualizar(tokenMaria, id, "99", "", "", "", "", "")),
                op, "404", SALA_NAO_ENCONTRADA);
        assertResposta(maria.enviar(atualizar(tokenMaria, id, "2", "", "", "", "", "")), op, "403", PERMISSAO);

        // participants (6) acima da capacity da sala de destino (4) -> 400, antes dos 409
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "2", "", "", "", "", "")), op, "400", DADOS_RESERVA);
        // Dia da semana fora dos slots da sala de destino -> 409 fora do funcionamento
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", SEGUNDA, "", "", "", "")), op, "409", FORA);
        // Auditorio so funciona segunda: trocar para ele mantendo o sabado -> 409; mudando o dia junto -> 200
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "3", "", "", "", "", "")), op, "409", FORA);
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "3", SEGUNDA, "07:30", "09:10", "", "")),
                op, "200", ATUALIZADA);
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "1", SABADO, "13:00", "14:40", "", "")),
                op, "200", ATUALIZADA);

        // Horario ocupado na sala de destino -> 409; a propria reserva nao conta (9.13)
        criarOk(maria, tokenMaria, "2", SABADO, "13:00", "13:50", "2");
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "2", "", "", "", "", "3")), op, "409", OCUPADO);
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", "", "13:00", "15:30", "", "")), op, "200", ATUALIZADA);

        // Sala de destino inactive -> 409; sair de uma inactive para uma active e permitido (9.5)
        inativar("2");
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "2", "", "14:40", "15:30", "", "3")),
                op, "409", INDISPONIVEL);
        inativar("1");
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", "", "", "", "Topico novo", "")), op, "200", ATUALIZADA);
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", OUTRO_SABADO, "", "", "", "")),
                op, "409", INDISPONIVEL);
        // A reserva esta 13:00-15:30 e o auditorio so funciona de manha: precisa mudar o horario junto
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "3", SEGUNDA, "", "", "", "")), op, "409", FORA);
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "3", SEGUNDA, "07:30", "08:20", "", "")),
                op, "200", ATUALIZADA);
        assertEquals("3", joao.enviar(ler(tokenJoao, id)).get("room_id").getAsString());

        // Data nova no passado -> 400 (9.3), depois do 403/409 e antes dos 409 de conflito
        assertResposta(joao.enviar(atualizar(tokenJoao, id, "", "2000-01-10", "", "", "", "")),
                op, "400", DADOS_RESERVA);
    }

    /** Regra 9.14: o mesmo usuario pode ter reservas simultaneas em salas diferentes. */
    @Test
    void mesmoUsuarioEmDuasSalasNoMesmoHorario() throws Exception {
        criarOk(joao, tokenJoao, "1", SABADO, "07:30", "08:20", "2");
        criarOk(joao, tokenJoao, "2", SABADO, "07:30", "08:20", "2");
        assertEquals("2", joao.enviar(linha("list_reservations", "token", tokenJoao)).get("count").getAsString());
    }

    /** Regra 5.6: trocas em sentidos opostos ao mesmo tempo nao travam (locks em ordem crescente de room_id). */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void trocasDeSalaEmSentidosOpostosNaoTravam() throws Exception {
        String a = criarOk(joao, tokenJoao, "1", SABADO, "07:30", "08:20", "2");
        String b = criarOk(maria, tokenMaria, "2", SABADO, "13:00", "13:50", "2");
        ExecutorService threads = Executors.newFixedThreadPool(2);
        for (int i = 0; i < 40; i++) {
            String destinoA = i % 2 == 0 ? "2" : "1";
            String destinoB = i % 2 == 0 ? "1" : "2";
            CountDownLatch largada = new CountDownLatch(1);
            Future<JsonObject> fa = threads.submit(() -> {
                largada.await();
                return joao.enviar(atualizar(tokenJoao, a, destinoA, "", "", "", "", ""));
            });
            Future<JsonObject> fb = threads.submit(() -> {
                largada.await();
                return maria.enviar(atualizar(tokenMaria, b, destinoB, "", "", "", "", ""));
            });
            largada.countDown();
            assertEquals("200", fa.get(10, TimeUnit.SECONDS).get("status").getAsString());
            assertEquals("200", fb.get(10, TimeUnit.SECONDS).get("status").getAsString());
        }
        threads.shutdown();
    }

    /** Item i com o update: varios clientes disputando o mesmo horario, por create e por troca de sala. */
    @Test
    void createEUpdateDisputandoOMesmoHorario() throws Exception {
        int clientes = 8;
        List<ServidorDeTeste.Cliente> conexoes = new ArrayList<>();
        List<String> linhas = new ArrayList<>();
        for (int i = 0; i < clientes; i++) {
            ServidorDeTeste.Cliente c = servidor.conectar();
            String token = c.cadastrarELogar("disputa" + (char) ('a' + i));
            conexoes.add(c);
            if (i % 2 == 0) {
                linhas.add(criar(token, "1", SABADO, "09:10", "11:10", "Disputa", "2"));
            } else {
                // Tem uma reserva na sala 2 e tenta move-la para o mesmo horario da sala 1
                String[][] origens = {{"07:30", "08:20"}, {"08:20", "09:10"}, {"13:00", "13:50"}, {"13:50", "14:40"}};
                String[] origem = origens[i / 2];
                String id = criarOk(c, token, "2", SABADO, origem[0], origem[1], "2");
                linhas.add(atualizar(token, id, "1", "", "09:10", "11:10", "", ""));
            }
        }
        CountDownLatch largada = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(clientes);
        List<Future<JsonObject>> respostas = new ArrayList<>();
        for (int i = 0; i < clientes; i++) {
            ServidorDeTeste.Cliente c = conexoes.get(i);
            String l = linhas.get(i);
            respostas.add(threads.submit(() -> {
                largada.await();
                return c.enviar(l);
            }));
        }
        largada.countDown();
        int sucesso = 0;
        for (Future<JsonObject> f : respostas) {
            JsonObject r = f.get(20, TimeUnit.SECONDS);
            if (r.get("status").getAsString().startsWith("20")) {
                sucesso++;
            } else {
                assertEquals("409", r.get("status").getAsString(), r.toString());
                assertEquals(OCUPADO, r.get("message").getAsString());
            }
        }
        threads.shutdown();
        for (ServidorDeTeste.Cliente c : conexoes) {
            c.close();
        }
        assertEquals(1, sucesso, "so um pode ficar com 09:10-11:10 na sala 1");
        JsonObject todas = admin.enviar(linha("list_reservations", "token", tokenAdmin, "scope", "all", "room_id", "1",
                "date", SABADO));
        assertEquals("1", todas.get("count").getAsString());
    }

    /** Regra 9.3 com reserva em andamento (depende da hora: pula fora do horario de aula). */
    @Test
    void reservaEmAndamentoPodeSerEncurtadaMasNaoMudarDeLugar() throws Exception {
        LocalDateTime agora = BancoDados.agoraServidor();
        LocalDate hoje = agora.toLocalDate();
        int dia = hoje.getDayOfWeek().getValue() + 1;
        assumeTrue(dia >= 2 && dia <= 7, "domingo nao tem aula");
        // Aula em andamento agora e a seguinte (para a reserva ir alem dela)
        String aula = null;
        for (String a : Horarios.AULAS) {
            LocalTime ini = LocalTime.parse(Horarios.inicio(a));
            LocalTime fim = LocalTime.parse(Horarios.fim(a));
            if (!agora.toLocalTime().isBefore(ini) && agora.toLocalTime().isBefore(fim.minusMinutes(1))) {
                aula = a;
            }
        }
        assumeTrue(aula != null && Horarios.AULAS.indexOf(aula) < Horarios.AULAS.size() - 1,
                "nenhuma aula em andamento agora");
        String seguinte = Horarios.AULAS.get(Horarios.AULAS.indexOf(aula) + 1);
        StringBuilder todos = new StringBuilder("[");
        for (String a : Horarios.AULAS) {
            todos.append(todos.length() > 1 ? "," : "").append('"').append(dia).append(a).append('"');
        }
        criarSala("Sala Hoje", "10", todos.append(']').toString());
        criarSala("Sala Hoje 2", "10", todos.toString());
        servidor.reservar("joao", 4, hoje.toString(), Horarios.inicio(aula), Horarios.fim(seguinte), 2);
        String op = "update_reservation_response";
        // Mudar so o topico de uma reserva em andamento: 200
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "", "", "Em andamento", "")), op, "200",
                ATUALIZADA);
        // Trocar de sala uma reserva que ja comecou: inicio resultante no passado -> 400
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "5", "", "", "", "", "")), op, "400", DADOS_RESERVA);
        // Encurtar ate o fim da aula atual (que ainda nao terminou) libera o resto: 200 ("UC libera a sala")
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "", Horarios.fim(aula), "", "")), op, "200",
                ATUALIZADA);
        assertEquals("true", maria.enviar(checar(tokenMaria, "4", hoje.toString(), Horarios.inicio(seguinte),
                Horarios.fim(seguinte))).get("available").getAsString());
        // Comecar hoje numa aula que ja comecou -> 400 na criacao
        assertResposta(maria.enviar(criar(tokenMaria, "5", hoje.toString(), Horarios.inicio(aula), Horarios.fim(aula),
                "Atrasada", "2")), "create_reservation_response", "400", DADOS_RESERVA);
    }

    // ================================================================== fluxo secundario 1: role falsificado

    /** Cliente comum manda "role": "admin" com o proprio token: o role nunca vem do cliente (3.14). */
    @Test
    void roleAdminComTokenDeUsuarioComum() throws Exception {
        String reservaMaria = criarOk(maria, tokenMaria, "1", SABADO, "07:30", "08:20", "2");
        String role = ",\"role\":\"admin\"";
        assertResposta(joao.enviar(comRole(linha("list_reservations", "token", tokenJoao, "scope", "all"), role)),
                "list_reservations_response", "403", PERMISSAO);
        assertResposta(joao.enviar(comRole(ler(tokenJoao, reservaMaria), role)),
                "read_reservation_response", "403", PERMISSAO);
        assertResposta(joao.enviar(comRole(apagar(tokenJoao, reservaMaria), role)),
                "delete_reservation_response", "403", PERMISSAO);
        assertResposta(joao.enviar(comRole(atualizar(tokenJoao, reservaMaria, "", "", "", "", "Roubo", ""), role)),
                "update_reservation_response", "403", PERMISSAO);
        assertResposta(joao.enviar(comRole("{\"op\":\"create_room\",\"token\":\"" + tokenJoao + "\",\"name\":\"Hack\","
                + "\"capacity\":\"5\",\"location\":\"X\",\"resources\":[],\"slots\":[\"7M1\"]}", role)),
                "create_room_response", "403", PERMISSAO);
        assertResposta(joao.enviar(comRole(linha("delete_room", "token", tokenJoao, "room_id", "1"), role)),
                "delete_room_response", "403", PERMISSAO);
        assertResposta(joao.enviar(comRole(linha("admin_list_users", "token", tokenJoao), role)),
                "admin_list_users_response", "403", PERMISSAO);
        // Promover a si mesmo pelo admin_update_user tambem nao passa
        assertResposta(joao.enviar(linha("admin_update_user", "token", tokenJoao, "target_user", "joao", "user", "",
                "password", "", "role", "admin")), "admin_update_user_response", "403", PERMISSAO);
        // Nada mudou: a reserva da maria continua dela e intacta
        JsonObject lida = maria.enviar(ler(tokenMaria, reservaMaria));
        assertEquals("maria", lida.get("user").getAsString());
        assertEquals("Aula", lida.get("topic").getAsString());
        assertEquals("user", joao.enviar(linha("read_user", "token", tokenJoao)).get("role").getAsString());
        // Agenda: quem nao e dono nem admin nao recebe o reservation_id, mesmo pedindo role admin
        JsonObject agenda = joao.enviar(comRole(linha("read_room", "token", tokenJoao, "room_id", "1", "date", SABADO),
                role));
        assertFalse(agenda.getAsJsonArray("agenda").get(0).getAsJsonObject().has("reservation_id"));
        // Token de outro usuario: joao usando o token da maria age como maria (o token identifica o autor, 3.8)
        assertEquals("maria", joao.enviar(linha("read_user", "token", tokenMaria)).get("user").getAsString());
    }

    // ================================================================== fluxo secundario 2: JSON fora do formato

    @Test
    void jsonForaDoFormatoNaoDerrubaAConexao() throws Exception {
        String[][] casos = {
                {"{\"op\":\"create_reservation\",", "Requisicao invalida"},
                {"nao e json", "Requisicao invalida"},
                {"[]", "Requisicao invalida"},
                {"42", "Requisicao invalida"},
                {"{}", "Requisicao invalida"},
                {"{\"op\":7}", "Requisicao invalida"},
                {"{\"op\":null}", "Requisicao invalida"},
                {"{\"op\":\"reservar_tudo\",\"token\":\"" + tokenJoao + "\"}", "Operacao desconhecida"},
                {"{\"op\":\"create_reservation_response\"}", "Operacao desconhecida"},
                {"{\"op\":\"CREATE_RESERVATION\"}", "Operacao desconhecida"},
                {"{\"op\":\"create_reservation\",\"token\":\"" + tokenJoao + "\",\"room_id\":\"1\"," + "x".repeat(8200)
                        + "}", "Mensagem excede o tamanho maximo"},
        };
        for (String[] caso : casos) {
            assertResposta(joao.enviar(caso[0]), "error", "400", caso[1]);
        }
        // Campos com tipo errado (numero, array, objeto, booleano) na reserva -> 400 da operacao
        String base = "{\"op\":\"create_reservation\",\"token\":\"" + tokenJoao + "\",\"room_id\":\"1\",\"date\":\""
                + SABADO + "\",\"start_time\":\"07:30\",\"end_time\":\"08:20\",\"topic\":\"Aula\",\"participants\":";
        for (String valor : List.of("2", "[\"2\"]", "{\"n\":\"2\"}", "true", "null", "\"\"", "\" 2\"")) {
            assertResposta(joao.enviar(base + valor + "}"), "create_reservation_response", "400", DADOS_RESERVA);
        }
        // Campo desconhecido e ignorado (2.9); chave com maiuscula e desconhecida, logo falta a obrigatoria
        assertResposta(joao.enviar(base + "\"2\",\"extra\":\"x\"}"), "create_reservation_response", "201", CRIADA);
        assertResposta(joao.enviar("{\"op\":\"create_reservation\",\"Token\":\"" + tokenJoao + "\",\"room_id\":\"1\","
                + "\"date\":\"" + SABADO + "\",\"start_time\":\"08:20\",\"end_time\":\"09:10\",\"topic\":\"Aula\","
                + "\"participants\":\"2\"}"), "create_reservation_response", "400", DADOS_RESERVA);
        // Depois de tudo isso a conexao e a sessao continuam valendo (1.12)
        assertResposta(joao.enviar(linha("read_user", "token", tokenJoao)), "read_user_response", "200", CONSULTA);
        // Filtros vazios no list_reservations -> 400 (2.14)
        assertResposta(joao.enviar(linha("list_reservations", "token", tokenJoao, "date", "")),
                "list_reservations_response", "400", FILTROS);
        assertResposta(joao.enviar(linha("list_reservations", "token", tokenJoao, "scope", "MINE")),
                "list_reservations_response", "400", FILTROS);
    }

    // ================================================================== fluxo secundario 3: conexao cortada

    /** Decisao do projeto: queda de conexao = logout. O usuario consegue logar de novo na hora. */
    @Test
    void conexaoCortadaNoMeioDaMensagemEncerraASessao() throws Exception {
        ServidorDeTeste.Cliente ana = servidor.conectar();
        String tokenAna = ana.cadastrarELogar("ana");
        String id = criarOk(ana, tokenAna, "1", SABADO, "07:30", "08:20", "2");
        ana.close();

        // Conexao crua: login e corte no meio de uma requisicao (sem o \n), sem logout
        try (Socket cru = new Socket("127.0.0.1", servidor.porta());
             ConexaoJson c = new ConexaoJson(cru, "Teste")) {
            c.enviarTexto("{\"op\":\"login\",\"email\":\"ana@email.com\",\"password\":\"senha123\"}");
            assertEquals("200", Json.parseObjeto(c.receber()).get("status").getAsString());
            OutputStream saida = cru.getOutputStream();
            saida.write("{\"op\":\"create_reservation\",\"token\":\"".getBytes(StandardCharsets.UTF_8));
            saida.flush();
            cru.setSoLinger(true, 0); // RST: corte abrupto
        }
        // O servidor segue atendendo os outros e o token antigo deixa de valer
        ServidorDeTeste.Cliente volta = servidor.conectar();
        String novo = esperarLogin(volta, "ana@email.com");
        assertResposta(volta.enviar(linha("read_user", "token", tokenAna)), "read_user_response", "401",
                "Token invalido ou expirado");
        // A reserva feita antes da queda continua la
        assertEquals("ana", volta.enviar(ler(novo, id)).get("user").getAsString());
        volta.close();
        assertResposta(joao.enviar(linha("read_user", "token", tokenJoao)), "read_user_response", "200", CONSULTA);
    }

    // ================================================================== fluxo secundario 4: varios logins

    @Test
    void variosLoginsNaMesmaConta() throws Exception {
        String login = "{\"op\":\"login\",\"email\":\"joao@email.com\",\"password\":\"senha123\"}";
        // Mesma conexao e outra conexao: 409 enquanto a sessao estiver ativa (3.5)
        assertResposta(joao.enviar(login), "login_response", "409", SESSAO_ATIVA);
        ServidorDeTeste.Cliente outra = servidor.conectar();
        assertResposta(outra.enviar(login), "login_response", "409", SESSAO_ATIVA);
        // Senha errada com sessao ativa: 401, nao revela a sessao (3.12)
        assertResposta(outra.enviar("{\"op\":\"login\",\"email\":\"joao@email.com\",\"password\":\"errada1\"}"),
                "login_response", "401", "Email ou senha incorretos");
        outra.close();

        // Muitos logins simultaneos numa conta sem sessao: um 200, o resto 409 (3.11)
        ServidorDeTeste.Cliente cadastro = servidor.conectar();
        cadastro.registrar("bia", "bia@email.com", "senha123");
        cadastro.close();
        int clientes = 10;
        List<ServidorDeTeste.Cliente> conexoes = new ArrayList<>();
        for (int i = 0; i < clientes; i++) {
            conexoes.add(servidor.conectar());
        }
        CountDownLatch largada = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(clientes);
        List<Future<JsonObject>> respostas = new ArrayList<>();
        for (ServidorDeTeste.Cliente c : conexoes) {
            respostas.add(threads.submit(() -> {
                largada.await();
                return c.enviar("{\"op\":\"login\",\"email\":\"bia@email.com\",\"password\":\"senha123\"}");
            }));
        }
        largada.countDown();
        int ok = 0;
        for (Future<JsonObject> f : respostas) {
            JsonObject r = f.get(10, TimeUnit.SECONDS);
            if ("200".equals(r.get("status").getAsString())) {
                ok++;
            } else {
                assertResposta(r, "login_response", "409", SESSAO_ATIVA);
            }
        }
        threads.shutdown();
        for (ServidorDeTeste.Cliente c : conexoes) {
            c.close();
        }
        assertEquals(1, ok);
    }

    // ================================================================== fluxo secundario 5: reservas duplicadas

    @Test
    void reservasDuplicadas() throws Exception {
        String op = "create_reservation_response";
        criarOk(joao, tokenJoao, "1", SABADO, "09:10", "11:10", "2");
        // O mesmo usuario de novo, outro usuario, sobreposicao parcial no comeco e no fim, periodo que contem
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "09:10", "11:10", "Aula", "2")), op, "409", OCUPADO);
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "09:10", "11:10", "Aula", "2")), op, "409", OCUPADO);
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "08:20", "10:00", "Aula", "2")), op, "409", OCUPADO);
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "10:20", "11:10", "Aula", "2")), op, "409", OCUPADO);
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "07:30", "11:10", "Aula", "2")), op, "409", OCUPADO);
        // Encostar (antes e depois) nao e conflito (5.4); mesma hora em outra sala ou outro dia tambem nao
        criarOk(maria, tokenMaria, "1", SABADO, "07:30", "09:10", "2");
        criarOk(maria, tokenMaria, "1", SABADO, "13:00", "13:50", "2");
        criarOk(maria, tokenMaria, "2", SABADO, "09:10", "11:10", "2");
        criarOk(maria, tokenMaria, "1", OUTRO_SABADO, "09:10", "11:10", "2");
        // Cancelada, o horario volta a ficar livre
        assertResposta(joao.enviar(apagar(tokenJoao, "1")), "delete_reservation_response", "200", CANCELADA);
        criarOk(maria, tokenMaria, "1", SABADO, "09:10", "10:00", "2");
    }

    // ================================================================== fronteiras das regras de negocio

    @Test
    void fronteirasDaReserva() throws Exception {
        String op = "create_reservation_response";
        // participants: = capacity passa, capacity + 1 nao; "0", "01" e 5 digitos reprovam a regex
        criarOk(joao, tokenJoao, "2", SABADO, "07:30", "08:20", "4");
        assertResposta(joao.enviar(criar(tokenJoao, "2", SABADO, "08:20", "09:10", "Aula", "5")),
                op, "400", DADOS_RESERVA);
        for (String p : List.of("0", "01", "10000", "-1", "1.5")) {
            assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "08:20", "09:10", "Aula", p)),
                    op, "400", DADOS_RESERVA);
        }
        // topic: 60 caracteres passa, 61 nao; acento e caractere fora da regex reprovam
        criarOk(joao, tokenJoao, "1", SABADO, "08:20", "09:10", "2", "a".repeat(60));
        for (String t : List.of("a".repeat(61), "Reuniao!", "Reuniao de projeção", "Reuniao_1", "")) {
            assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "09:10", "10:00", t, "2")),
                    op, "400", DADOS_RESERVA);
        }
        // start/end: so inicio e fim de aula (8.3); o intervalo entre M3 e M4 nao e horario
        for (String[] h : new String[][] {{"7:30", "08:20"}, {"07:30", "8:20"}, {"10:00", "10:20"},
                {"07:30", "07:30"}, {"08:20", "07:30"}, {"23:00", "23:00"}, {"07:30", "24:00"}}) {
            assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, h[0], h[1], "Aula", "2")),
                    op, "400", DADOS_RESERVA);
        }
        // Atravessar o intervalo ocupa M3 e M4 (09:10-11:10)
        criarOk(joao, tokenJoao, "1", SABADO, "09:10", "11:10", "2");
        // room_id: 10 digitos inexistente -> 404; 11 digitos -> 400
        assertResposta(joao.enviar(criar(tokenJoao, "9999999999", SABADO, "07:30", "08:20", "Aula", "2")),
                op, "404", SALA_NAO_ENCONTRADA);
        assertResposta(joao.enviar(criar(tokenJoao, "99999999999", SABADO, "07:30", "08:20", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        // date: 29/02 so em ano bissexto; mes 13, dia 32 e formato errado -> 400
        assertResposta(joao.enviar(criar(tokenJoao, "3", "2097-02-29", "07:30", "08:20", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "3", "2096-02-29", "07:30", "08:20", "Aula", "2")),
                op, "409", FORA); // existe (quarta-feira), mas o auditorio so funciona segunda
        for (String d : List.of("2099-13-01", "2099-01-32", "10/01/2099", "2099-1-10", "")) {
            assertResposta(joao.enviar(criar(tokenJoao, "1", d, "07:30", "08:20", "Aula", "2")),
                    op, "400", DADOS_RESERVA);
        }
        // Ultima aula da noite: 22:10-23:00 existe; a sala 3 nao funciona a noite -> 409
        assertResposta(joao.enviar(criar(tokenJoao, "3", SEGUNDA, "22:10", "23:00", "Aula", "2")), op, "409", FORA);
        // reservation_id: 0 e numero valido (404), 11 digitos nao
        assertResposta(joao.enviar(ler(tokenJoao, "0")), "read_reservation_response", "404", RESERVA_NAO_ENCONTRADA);
        assertResposta(joao.enviar(ler(tokenJoao, "12345678901")), "read_reservation_response", "400", DADOS);
    }

    // ================================================================== apoio

    private void criarSala(String nome, String capacidade, String slots) throws Exception {
        assertResposta(admin.enviar("{\"op\":\"create_room\",\"token\":\"" + tokenAdmin + "\",\"name\":\"" + nome
                        + "\",\"capacity\":\"" + capacidade + "\",\"location\":\"Bloco B\",\"resources\":[],\"slots\":"
                        + slots + "}"),
                "create_room_response", "201", "Sala cadastrada com sucesso");
    }

    private void inativar(String roomId) throws Exception {
        assertResposta(admin.enviar(linha("update_room", "token", tokenAdmin, "room_id", roomId, "name", "",
                        "capacity", "", "location", "", "room_status", "inactive")),
                "update_room_response", "200", "Sala atualizada com sucesso");
    }

    private static String criarOk(ServidorDeTeste.Cliente c, String token, String sala, String date, String inicio,
                                  String fim, String participants) throws Exception {
        return criarOk(c, token, sala, date, inicio, fim, participants, "Aula");
    }

    private static String criarOk(ServidorDeTeste.Cliente c, String token, String sala, String date, String inicio,
                                  String fim, String participants, String topic) throws Exception {
        JsonObject r = c.enviar(criar(token, sala, date, inicio, fim, topic, participants));
        assertResposta(r, "create_reservation_response", "201", CRIADA);
        return r.get("reservation_id").getAsString();
    }

    /** Depois de uma queda, o servidor leva um instante para perceber; tenta o login por ate 5 s. */
    private static String esperarLogin(ServidorDeTeste.Cliente c, String email) throws Exception {
        long limite = System.currentTimeMillis() + 5000;
        while (true) {
            JsonObject r = c.enviar("{\"op\":\"login\",\"email\":\"" + email + "\",\"password\":\"senha123\"}");
            if ("200".equals(r.get("status").getAsString())) {
                return r.get("token").getAsString();
            }
            assertTrue(System.currentTimeMillis() < limite, "login continuou bloqueado apos a queda: " + r);
            Thread.sleep(100);
        }
    }

    private static JsonObject sala(JsonObject resposta, String roomId) {
        for (JsonElement s : resposta.getAsJsonArray("rooms")) {
            if (roomId.equals(s.getAsJsonObject().get("room_id").getAsString())) {
                return s.getAsJsonObject();
            }
        }
        throw new AssertionError("sala " + roomId + " ausente em " + resposta);
    }

    private static String comRole(String json, String role) {
        return json.substring(0, json.length() - 1) + role + "}";
    }

    private static String checar(String token, String roomId, String date, String inicio, String fim) {
        return linha("check_availability", "token", token, "room_id", roomId, "date", date, "start_time", inicio,
                "end_time", fim);
    }

    private static String criar(String token, String roomId, String date, String inicio, String fim, String topic,
                                String participants) {
        return linha("create_reservation", "token", token, "room_id", roomId, "date", date, "start_time", inicio,
                "end_time", fim, "topic", topic, "participants", participants);
    }

    private static String ler(String token, String id) {
        return linha("read_reservation", "token", token, "reservation_id", id);
    }

    /** update_reservation com room_id e date (v2.10): "" vai como "" (nao alterar). */
    private static String atualizar(String token, String id, String roomId, String date, String inicio, String fim,
                                    String topic, String participants) {
        return linha("update_reservation", "token", token, "reservation_id", id, "room_id", roomId, "date", date,
                "start_time", inicio, "end_time", fim, "topic", topic, "participants", participants);
    }

    private static String apagar(String token, String id) {
        return linha("delete_reservation", "token", token, "reservation_id", id);
    }

    private static String linha(String op, String... chavesEValores) {
        JsonObject json = new JsonObject();
        json.addProperty("op", op);
        for (int i = 0; i < chavesEValores.length; i += 2) {
            json.addProperty(chavesEValores[i], chavesEValores[i + 1]);
        }
        return Json.GSON.toJson(json);
    }
}
