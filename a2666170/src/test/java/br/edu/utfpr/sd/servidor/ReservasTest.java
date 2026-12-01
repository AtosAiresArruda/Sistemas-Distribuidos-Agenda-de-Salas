package br.edu.utfpr.sd.servidor;

import static br.edu.utfpr.sd.servidor.ServidorDeTeste.assertResposta;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import br.edu.utfpr.sd.comum.Json;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Versao final (itens b-f do cliente e i-m do servidor): check_availability, create_reservation, list_reservations
 * (mine), read_reservation, update_reservation e delete_reservation contra um servidor real, com a message exata
 * de cada erro, a ordem de validacao da secao 4 e a corrida de reservas simultaneas (regras 5.1 e 5.3).
 */
class ReservasTest {

    private static final String TOKEN_FALSO = "c0fc3c713f09a43384ac08f7d91fca430dcbc6466fff9284ce4571bdc2c8f9f9";
    private static final String DADOS = "Dados em formato invalido";
    private static final String DADOS_RESERVA = "Dados da reserva em formato invalido";
    private static final String CONSULTA = "Consulta realizada com sucesso";
    private static final String PERMISSAO = "Permissao insuficiente";
    private static final String TOKEN_INVALIDO = "Token invalido ou expirado";
    private static final String RESERVA_NAO_ENCONTRADA = "Reserva nao encontrada";
    private static final String SALA_NAO_ENCONTRADA = "Sala nao encontrada";
    private static final String OCUPADO = "Sala ja reservada no periodo solicitado";
    private static final String INDISPONIVEL = "Sala indisponivel para reserva";
    private static final String FORA = "Horario fora do funcionamento da sala";
    private static final String ENCERRADA = "Reserva ja encerrada";

    // 2099-01-10 e um sabado (dia 7 no codigo da UTFPR); 2099-01-11, domingo; 2000-01-08, sabado no passado
    private static final String SABADO = "2099-01-10";
    private static final String DOMINGO = "2099-01-11";
    private static final String PASSADO = "2000-01-08";
    // Sala 1 funciona no sabado de manha (M1 a M4) e a tarde (T1 a T3), capacidade 10
    private static final String SLOTS = "[\"7M1\",\"7M2\",\"7M3\",\"7M4\",\"7T1\",\"7T2\",\"7T3\"]";

    @TempDir
    Path pasta;

    private ServidorDeTeste servidor;
    private ServidorDeTeste.Cliente admin;
    private ServidorDeTeste.Cliente joao;
    private ServidorDeTeste.Cliente maria;
    private String tokenAdmin;
    private String tokenJoao;
    private String tokenMaria;

    @BeforeEach
    void iniciar() throws Exception {
        servidor = new ServidorDeTeste(pasta);
        admin = servidor.conectar();
        joao = servidor.conectar();
        maria = servidor.conectar();
        tokenAdmin = admin.logarAdmin();
        tokenJoao = joao.cadastrarELogar("joao");
        tokenMaria = maria.cadastrarELogar("maria");
        assertResposta(admin.enviar("{\"op\":\"create_room\",\"token\":\"" + tokenAdmin + "\",\"name\":\"Sala B12\","
                        + "\"capacity\":\"10\",\"location\":\"Bloco B\",\"resources\":[],\"slots\":" + SLOTS + "}"),
                "create_room_response", "201", "Sala cadastrada com sucesso");
    }

    @AfterEach
    void encerrar() throws Exception {
        admin.close();
        joao.close();
        maria.close();
        servidor.close();
    }

    // ------------------------------------------------------------------ fluxo principal

    @Test
    void fluxoCompletoDoUsuarioComum() throws Exception {
        // b) disponibilidade
        JsonObject disp = joao.enviar(checar(tokenJoao, "1", SABADO, "07:30", "09:10"));
        assertResposta(disp, "check_availability_response", "200", CONSULTA);
        assertEquals("1", disp.get("room_id").getAsString());
        assertEquals(SABADO, disp.get("date").getAsString());
        assertEquals("07:30", disp.get("start_time").getAsString());
        assertEquals("09:10", disp.get("end_time").getAsString());
        assertEquals("true", disp.get("available").getAsString());

        // d) reserva: 201 com o reservation_id
        JsonObject criada = joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "09:10", "Reuniao de projeto", "6"));
        assertResposta(criada, "create_reservation_response", "201", "Reserva realizada com sucesso");
        assertEquals("1", criada.get("reservation_id").getAsString());
        assertEquals("false", joao.enviar(checar(tokenJoao, "1", SABADO, "07:30", "09:10"))
                .get("available").getAsString());

        // c) minhas reservas (lista) e por ID
        JsonObject lista = joao.enviar("{\"op\":\"list_reservations\",\"token\":\"" + tokenJoao
                + "\",\"scope\":\"mine\"}");
        assertResposta(lista, "list_reservations_response", "200", CONSULTA);
        assertEquals("1", lista.get("count").getAsString());
        JsonObject item = lista.getAsJsonArray("reservations").get(0).getAsJsonObject();
        assertEquals(List.of("reservation_id", "room_id", "name", "user", "date", "start_time", "end_time", "topic",
                "participants"), List.copyOf(item.keySet()));
        assertEquals("Sala B12", item.get("name").getAsString());
        assertEquals("joao", item.get("user").getAsString());

        JsonObject lida = joao.enviar(ler(tokenJoao, "1"));
        assertResposta(lida, "read_reservation_response", "200", CONSULTA);
        assertEquals("1", lida.get("reservation_id").getAsString());
        assertEquals("1", lida.get("room_id").getAsString());
        assertEquals("Sala B12", lida.get("name").getAsString());
        assertEquals("joao", lida.get("user").getAsString());
        assertEquals(SABADO, lida.get("date").getAsString());
        assertEquals("07:30", lida.get("start_time").getAsString());
        assertEquals("09:10", lida.get("end_time").getAsString());
        assertEquals("Reuniao de projeto", lida.get("topic").getAsString());
        assertEquals("6", lida.get("participants").getAsString());
        assertTrue(lida.get("created_at").getAsString()
                .matches("^[0-9]{4}-[0-9]{2}-[0-9]{2} ([01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9]$"), lida.toString());

        // e) atualiza: estende o fim (passando pelo intervalo, M3 e M4) e muda os participantes
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "11:10", "", "8")),
                "update_reservation_response", "200", "Reserva atualizada com sucesso");
        lida = joao.enviar(ler(tokenJoao, "1"));
        assertEquals("07:30", lida.get("start_time").getAsString());
        assertEquals("11:10", lida.get("end_time").getAsString());
        assertEquals("Reuniao de projeto", lida.get("topic").getAsString());
        assertEquals("8", lida.get("participants").getAsString());

        // A agenda do read_room mostra os horarios ocupados e quem reservou
        JsonObject sala = maria.enviar("{\"op\":\"read_room\",\"token\":\"" + tokenMaria + "\",\"room_id\":\"1\","
                + "\"date\":\"" + SABADO + "\"}");
        JsonArray agenda = sala.getAsJsonArray("agenda");
        assertEquals("indisponivel", agenda.get(3).getAsJsonObject().get("slot_status").getAsString());
        assertEquals("joao", agenda.get(3).getAsJsonObject().get("user").getAsString());
        assertEquals("livre", agenda.get(4).getAsJsonObject().get("slot_status").getAsString());

        // f) cancela: libera a sala na hora
        assertResposta(joao.enviar(apagar(tokenJoao, "1")),
                "delete_reservation_response", "200", "Reserva cancelada com sucesso");
        assertEquals("0", joao.enviar("{\"op\":\"list_reservations\",\"token\":\"" + tokenJoao + "\"}")
                .get("count").getAsString());
        assertEquals("true", joao.enviar(checar(tokenJoao, "1", SABADO, "07:30", "11:10"))
                .get("available").getAsString());
        assertResposta(joao.enviar(ler(tokenJoao, "1")), "read_reservation_response", "404", RESERVA_NAO_ENCONTRADA);
    }

    // ------------------------------------------------------------------ check_availability

    @Test
    void checkAvailabilityErrosERegras() throws Exception {
        String op = "check_availability_response";
        // 400: campo ausente, null, horario fora da tabela, fim <= inicio, data inexistente, token ausente
        assertResposta(joao.enviar("{\"op\":\"check_availability\",\"token\":\"" + tokenJoao + "\",\"room_id\":\"1\","
                + "\"date\":\"" + SABADO + "\",\"start_time\":\"07:30\"}"), op, "400", DADOS);
        assertResposta(joao.enviar("{\"op\":\"check_availability\",\"token\":\"" + tokenJoao + "\",\"room_id\":null,"
                + "\"date\":\"" + SABADO + "\",\"start_time\":\"07:30\",\"end_time\":\"08:20\"}"), op, "400", DADOS);
        assertResposta(joao.enviar(checar(tokenJoao, "1", SABADO, "07:31", "08:20")), op, "400", DADOS);
        assertResposta(joao.enviar(checar(tokenJoao, "1", SABADO, "09:10", "09:10")), op, "400", DADOS);
        assertResposta(joao.enviar(checar(tokenJoao, "1", SABADO, "10:20", "09:10")), op, "400", DADOS);
        assertResposta(joao.enviar(checar(tokenJoao, "1", "2099-02-30", "07:30", "08:20")), op, "400", DADOS);
        assertResposta(joao.enviar("{\"op\":\"check_availability\",\"room_id\":\"1\",\"date\":\"" + SABADO
                + "\",\"start_time\":\"07:30\",\"end_time\":\"08:20\"}"), op, "400", DADOS);
        // 400 antes do 401 (secao 4)
        assertResposta(joao.enviar(checar(TOKEN_FALSO, "1", SABADO, "09:10", "08:20")), op, "400", DADOS);
        assertResposta(joao.enviar(checar(TOKEN_FALSO, "1", SABADO, "07:30", "08:20")), op, "401", TOKEN_INVALIDO);
        assertResposta(joao.enviar(checar(tokenJoao, "99", SABADO, "07:30", "08:20")), op, "404", SALA_NAO_ENCONTRADA);

        // Data passada e aceita (9.4); domingo e aula fora dos slots dao false (8.4)
        assertResposta(joao.enviar(checar(tokenJoao, "1", PASSADO, "07:30", "08:20")), op, "200", CONSULTA);
        assertEquals("false", joao.enviar(checar(tokenJoao, "1", DOMINGO, "07:30", "08:20"))
                .get("available").getAsString());
        assertEquals("false", joao.enviar(checar(tokenJoao, "1", SABADO, "13:00", "16:40"))
                .get("available").getAsString());
        // Sala inactive -> false
        inativar();
        assertEquals("false", joao.enviar(checar(tokenJoao, "1", SABADO, "07:30", "08:20"))
                .get("available").getAsString());
    }

    // ------------------------------------------------------------------ create_reservation

    @Test
    void createReservationErrosDeFormato() throws Exception {
        String op = "create_reservation_response";
        assertResposta(joao.enviar("{\"op\":\"create_reservation\",\"token\":\"" + tokenJoao + "\",\"room_id\":\"1\","
                + "\"date\":\"" + SABADO + "\",\"start_time\":\"07:30\",\"end_time\":\"08:20\",\"participants\":\"2\"}"),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar("{\"op\":\"create_reservation\",\"token\":\"" + tokenJoao + "\",\"room_id\":\"1\","
                + "\"date\":\"" + SABADO + "\",\"start_time\":\"07:30\",\"end_time\":\"08:20\",\"topic\":\"Aula\","
                + "\"participants\":2}"), op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "", "2")), op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Reuniao!", "2")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "0")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "02")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "x", SABADO, "07:30", "08:20", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", "2099-02-30", "07:30", "08:20", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "08:20", "08:20", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:00", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        // Regra 9.3: comecar no passado -> 400, antes do 401 e do 404
        assertResposta(joao.enviar(criar(tokenJoao, "1", PASSADO, "07:30", "08:20", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(TOKEN_FALSO, "99", PASSADO, "07:30", "08:20", "Aula", "2")),
                op, "400", DADOS_RESERVA);
        // Token ausente -> 400 com a message da operacao (regra 4.2)
        assertResposta(joao.enviar("{\"op\":\"create_reservation\",\"room_id\":\"1\",\"date\":\"" + SABADO + "\","
                + "\"start_time\":\"07:30\",\"end_time\":\"08:20\",\"topic\":\"Aula\",\"participants\":\"2\"}"),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(TOKEN_FALSO, "1", SABADO, "07:30", "08:20", "Aula", "2")),
                op, "401", TOKEN_INVALIDO);
    }

    @Test
    void createReservationOrdemDos404E409() throws Exception {
        String op = "create_reservation_response";
        // 404 vem antes do 400 de participants > capacity
        assertResposta(joao.enviar(criar(tokenJoao, "99", SABADO, "07:30", "08:20", "Aula", "50")),
                op, "404", SALA_NAO_ENCONTRADA);
        // participants > capacity (10) -> 400, antes dos 409
        assertResposta(joao.enviar(criar(tokenJoao, "1", DOMINGO, "07:30", "08:20", "Aula", "11")),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "10")),
                op, "201", "Reserva realizada com sucesso");

        // Fora do funcionamento: domingo e T4 (a sala vai ate T3)
        assertResposta(joao.enviar(criar(tokenJoao, "1", DOMINGO, "07:30", "08:20", "Aula", "2")), op, "409", FORA);
        assertResposta(joao.enviar(criar(tokenJoao, "1", SABADO, "14:40", "16:40", "Aula", "2")), op, "409", FORA);
        // Fora do funcionamento vem antes do periodo ocupado (8.4)
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "07:30", "13:50", "Aula", "2")), op, "409", FORA);
        // Periodo ocupado (5.4): sobrepor e 409, encostar nao e conflito
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "07:30", "09:10", "Aula", "2")), op, "409", OCUPADO);
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "08:20", "09:10", "Aula", "2")),
                op, "201", "Reserva realizada com sucesso");

        // Sala inactive vem antes de tudo nos 409
        inativar();
        assertResposta(maria.enviar(criar(tokenMaria, "1", DOMINGO, "07:30", "08:20", "Aula", "2")),
                op, "409", INDISPONIVEL);
        assertResposta(maria.enviar(criar(tokenMaria, "1", SABADO, "09:10", "10:00", "Aula", "2")),
                op, "409", INDISPONIVEL);
    }

    /** Item i: varios clientes reservando a mesma sala e horario ao mesmo tempo: um 201 e o resto 409 (5.3). */
    @Test
    void reservasSimultaneasNaoDuplicam() throws Exception {
        int clientes = 12;
        List<ServidorDeTeste.Cliente> conexoes = new ArrayList<>();
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < clientes; i++) {
            ServidorDeTeste.Cliente c = servidor.conectar();
            conexoes.add(c);
            tokens.add(c.cadastrarELogar("corrida" + (char) ('a' + i)));
        }
        CountDownLatch largada = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(clientes);
        List<Future<JsonObject>> respostas = new ArrayList<>();
        for (int i = 0; i < clientes; i++) {
            ServidorDeTeste.Cliente c = conexoes.get(i);
            String linha = criar(tokens.get(i), "1", SABADO, "13:00", "14:40", "Corrida", "3");
            respostas.add(threads.submit(() -> {
                largada.await();
                return c.enviar(linha);
            }));
        }
        largada.countDown();
        int criadas = 0;
        int conflitos = 0;
        for (Future<JsonObject> f : respostas) {
            JsonObject r = f.get();
            if ("201".equals(r.get("status").getAsString())) {
                criadas++;
            } else {
                assertResposta(r, "create_reservation_response", "409", OCUPADO);
                conflitos++;
            }
        }
        threads.shutdown();
        for (ServidorDeTeste.Cliente c : conexoes) {
            c.close();
        }
        assertEquals(1, criadas);
        assertEquals(clientes - 1, conflitos);
        JsonObject todas = admin.enviar("{\"op\":\"list_reservations\",\"token\":\"" + tokenAdmin
                + "\",\"scope\":\"all\",\"room_id\":\"1\"}");
        assertEquals("1", todas.get("count").getAsString());
    }

    // ------------------------------------------------------------------ read_reservation

    @Test
    void readReservationPermissoes() throws Exception {
        String op = "read_reservation_response";
        joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "2"));
        assertResposta(joao.enviar(ler(tokenJoao, "abc")), op, "400", DADOS);
        assertResposta(joao.enviar("{\"op\":\"read_reservation\",\"reservation_id\":\"1\"}"), op, "400", DADOS);
        assertResposta(joao.enviar(ler(TOKEN_FALSO, "1")), op, "401", TOKEN_INVALIDO);
        // 404 antes do 403
        assertResposta(maria.enviar(ler(tokenMaria, "99")), op, "404", RESERVA_NAO_ENCONTRADA);
        assertResposta(maria.enviar(ler(tokenMaria, "1")), op, "403", PERMISSAO);
        // Admin le reservas de terceiros (3.14)
        JsonObject lida = admin.enviar(ler(tokenAdmin, "1"));
        assertResposta(lida, op, "200", CONSULTA);
        assertEquals("joao", lida.get("user").getAsString());
        // Usuario comum nao lista as reservas de todos
        assertResposta(maria.enviar("{\"op\":\"list_reservations\",\"token\":\"" + tokenMaria + "\",\"scope\":\"all\"}"),
                "list_reservations_response", "403", PERMISSAO);
        assertEquals("0", maria.enviar("{\"op\":\"list_reservations\",\"token\":\"" + tokenMaria + "\"}")
                .get("count").getAsString());
    }

    // ------------------------------------------------------------------ update_reservation

    @Test
    void updateReservationFormatoENadaParaAtualizar() throws Exception {
        String op = "update_reservation_response";
        joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "2"));
        // Regra 9.10 (v2.10): room_id e date sao aceitos; fora do formato, null ou data inexistente -> 400
        assertResposta(joao.enviar("{\"op\":\"update_reservation\",\"token\":\"" + tokenJoao + "\",\"reservation_id\":"
                + "\"1\",\"room_id\":\"x\",\"start_time\":\"\",\"end_time\":\"\",\"topic\":\"Novo\",\"participants\":\"\"}"),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar("{\"op\":\"update_reservation\",\"token\":\"" + tokenJoao + "\",\"reservation_id\":"
                + "\"1\",\"room_id\":null,\"start_time\":\"\",\"end_time\":\"\",\"topic\":\"Novo\",\"participants\":\"\"}"),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar("{\"op\":\"update_reservation\",\"token\":\"" + tokenJoao + "\",\"reservation_id\":"
                + "\"1\",\"date\":\"2099-02-30\",\"start_time\":\"\",\"end_time\":\"\",\"topic\":\"Novo\","
                + "\"participants\":\"\"}"), op, "400", DADOS_RESERVA);
        // Campo obrigatorio ausente ou null
        assertResposta(joao.enviar("{\"op\":\"update_reservation\",\"token\":\"" + tokenJoao + "\",\"reservation_id\":"
                + "\"1\",\"start_time\":\"\",\"end_time\":\"\",\"topic\":\"Novo\"}"), op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar("{\"op\":\"update_reservation\",\"token\":\"" + tokenJoao + "\",\"reservation_id\":"
                + "\"1\",\"start_time\":null,\"end_time\":\"\",\"topic\":\"Novo\",\"participants\":\"\"}"),
                op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "07:31", "", "", "")), op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "09:10", "08:20", "", "")), op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "", "0")), op, "400", DADOS_RESERVA);
        // Regra 2.13: tudo vazio -> 400 "Nenhum dado para atualizar", depois dos outros 400 e antes do 401/404
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "", "")), op, "400", "Nenhum dado para atualizar");
        assertResposta(joao.enviar(atualizar(TOKEN_FALSO, "99", "", "", "", "")),
                op, "400", "Nenhum dado para atualizar");
        assertResposta(joao.enviar(atualizar(TOKEN_FALSO, "1", "", "", "Novo", "")), op, "401", TOKEN_INVALIDO);
        // Valor igual ao atual conta como alteracao (2.15)
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "Aula", "2")),
                op, "200", "Reserva atualizada com sucesso");
    }

    @Test
    void updateReservationPermissaoERegras() throws Exception {
        String op = "update_reservation_response";
        joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "2"));
        maria.enviar(criar(tokenMaria, "1", SABADO, "09:10", "10:00", "Outra", "2"));
        // 404 antes do 403; so o dono altera, inclusive para o admin (9.9)
        assertResposta(maria.enviar(atualizar(tokenMaria, "99", "", "", "Novo", "")), op, "404", RESERVA_NAO_ENCONTRADA);
        assertResposta(maria.enviar(atualizar(tokenMaria, "1", "", "", "Novo", "")), op, "403", PERMISSAO);
        assertResposta(admin.enviar(atualizar(tokenAdmin, "1", "", "", "Novo", "")), op, "403", PERMISSAO);
        // 400 que depende do registro: participants > capacity; fim resultante <= inicio
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "", "11")), op, "400", DADOS_RESERVA);
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "08:20", "", "", "")), op, "400", DADOS_RESERVA);
        // 409: novo horario fora do funcionamento; sobrepoe a reserva da maria
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "16:40", "", "")), op, "409", FORA);
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "10:00", "", "")), op, "409", OCUPADO);
        // Mudar o proprio horario sobre ele mesmo nao conflita (ignora a propria reserva); encostar tambem nao
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "09:10", "", "")),
                op, "200", "Reserva atualizada com sucesso");
        // Regra 9.5: sala inactive bloqueia mudar o horario, mas permite topic/participants
        inativar();
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "08:20", "", "", "")), op, "409", INDISPONIVEL);
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "Novo topico", "5")),
                op, "200", "Reserva atualizada com sucesso");
        JsonObject lida = joao.enviar(ler(tokenJoao, "1"));
        assertEquals("09:10", lida.get("end_time").getAsString());
        assertEquals("Novo topico", lida.get("topic").getAsString());
        assertEquals("5", lida.get("participants").getAsString());
    }

    @Test
    void reservaEncerradaNaoMudaNemCancela() throws Exception {
        servidor.reservar("joao", 1, PASSADO, "07:30", "08:20", 2);
        assertResposta(joao.enviar(atualizar(tokenJoao, "1", "", "", "Novo", "")),
                "update_reservation_response", "409", ENCERRADA);
        assertResposta(joao.enviar(apagar(tokenJoao, "1")), "delete_reservation_response", "409", ENCERRADA);
        // 403 vem antes do 409 de encerrada (secao 4)
        assertResposta(maria.enviar(apagar(tokenMaria, "1")), "delete_reservation_response", "403", PERMISSAO);
        // Leitura da reserva encerrada continua valendo
        assertResposta(joao.enviar(ler(tokenJoao, "1")), "read_reservation_response", "200", CONSULTA);
    }

    // ------------------------------------------------------------------ delete_reservation

    @Test
    void deleteReservationPermissoes() throws Exception {
        String op = "delete_reservation_response";
        joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "2"));
        assertResposta(joao.enviar(apagar(tokenJoao, "1a")), op, "400", DADOS);
        assertResposta(joao.enviar("{\"op\":\"delete_reservation\",\"token\":\"" + tokenJoao + "\"}"), op, "400", DADOS);
        assertResposta(joao.enviar(apagar(TOKEN_FALSO, "1")), op, "401", TOKEN_INVALIDO);
        assertResposta(maria.enviar(apagar(tokenMaria, "99")), op, "404", RESERVA_NAO_ENCONTRADA);
        assertResposta(maria.enviar(apagar(tokenMaria, "1")), op, "403", PERMISSAO);
        // Admin cancela reservas de terceiros (3.14)
        assertResposta(admin.enviar(apagar(tokenAdmin, "1")), op, "200", "Reserva cancelada com sucesso");
        assertResposta(joao.enviar(apagar(tokenJoao, "1")), op, "404", RESERVA_NAO_ENCONTRADA);
        // O reservation_id nunca volta a ser usado
        JsonObject nova = joao.enviar(criar(tokenJoao, "1", SABADO, "07:30", "08:20", "Aula", "2"));
        assertEquals("2", nova.get("reservation_id").getAsString());
    }

    @Test
    void operacoesDeReservaNaoSaoMaisDesconhecidas() throws Exception {
        for (String op : List.of("check_availability", "create_reservation", "read_reservation", "update_reservation",
                "delete_reservation")) {
            JsonObject r = joao.enviar("{\"op\":\"" + op + "\",\"token\":\"" + TOKEN_FALSO + "\"}");
            assertEquals(op + "_response", r.get("op").getAsString(), r.toString());
            assertEquals("400", r.get("status").getAsString());
            assertFalse(r.get("message").getAsString().contains("Operacao"));
        }
    }

    // ------------------------------------------------------------------ apoio

    private void inativar() throws Exception {
        assertResposta(admin.enviar("{\"op\":\"update_room\",\"token\":\"" + tokenAdmin + "\",\"room_id\":\"1\","
                        + "\"name\":\"\",\"capacity\":\"\",\"location\":\"\",\"resources\":[],\"room_status\":\"inactive\"}"),
                "update_room_response", "200", "Sala atualizada com sucesso");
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

    private static String atualizar(String token, String id, String inicio, String fim, String topic,
                                    String participants) {
        return linha("update_reservation", "token", token, "reservation_id", id, "start_time", inicio,
                "end_time", fim, "topic", topic, "participants", participants);
    }

    private static String apagar(String token, String id) {
        return linha("delete_reservation", "token", token, "reservation_id", id);
    }

    /** JSON em linha unica, com "op" primeiro e os pares chave/valor (todos strings) na ordem dada. */
    private static String linha(String op, String... chavesEValores) {
        JsonObject json = new JsonObject();
        json.addProperty("op", op);
        for (int i = 0; i < chavesEValores.length; i += 2) {
            json.addProperty(chavesEValores[i], chavesEValores[i + 1]);
        }
        return Json.GSON.toJson(json);
    }
}
