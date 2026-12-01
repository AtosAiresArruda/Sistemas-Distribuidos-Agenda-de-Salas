package br.edu.utfpr.sd.servidor;

import br.edu.utfpr.sd.comum.ConexaoJson;
import br.edu.utfpr.sd.comum.Horarios;
import br.edu.utfpr.sd.comum.Json;
import br.edu.utfpr.sd.servidor.BancoDados.ReservaCompleta;
import br.edu.utfpr.sd.servidor.BancoDados.ReservaDoDia;
import br.edu.utfpr.sd.servidor.BancoDados.Sala;
import br.edu.utfpr.sd.servidor.BancoDados.Usuario;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/** Thread que atende um cliente: le cada requisicao, processa e envia exatamente uma resposta. */
public class TratadorCliente extends Thread {

    // Protocolo 1.9: conexao encerrada apos 300 s de inatividade. Por decisao do projeto,
    // o token da conexao e invalidado nesse caso tambem (ver encerrarSessao)
    private static final int TIMEOUT_INATIVIDADE_MS = 300_000;

    // Aba "Dicionario" do protocolo
    private static final Pattern USER = Pattern.compile("^[a-z]{1,30}$");
    private static final Pattern PASSWORD = Pattern.compile("^[A-Za-z0-9]{1,20}$");
    private static final Pattern EMAIL = Pattern.compile("^[a-z0-9._-]+@[a-z0-9-]+(\\.[a-z0-9-]+)*\\.[a-z]{2,}$");
    // Dicionario (v2.9.1): email com no maximo 100 caracteres
    private static final int EMAIL_MAXIMO = 100;
    private static final Pattern TOKEN = Pattern.compile("^[a-f0-9]{64}$");

    private static final Pattern ROOM_ID = Pattern.compile("^[0-9]{1,10}$");
    private static final Pattern NAME = Pattern.compile("^[A-Za-z0-9 -]{1,30}$");
    private static final Pattern CAPACITY = Pattern.compile("^[1-9][0-9]{0,3}$");
    private static final Pattern LOCATION = Pattern.compile("^[A-Za-z0-9 ,.-]{1,60}$");
    // Regex do dicionario (v2.9): mes 01-12 e dia 01-31; a data tambem precisa existir no calendario (regra 9.2)
    private static final Pattern DATE = Pattern.compile("^[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])$");
    // Regra 9.7: cada recurso segue esta regex e nao pode ser "0" (reservado para apagar todos no update_room)
    private static final Pattern RESOURCE = Pattern.compile("^[A-Za-z0-9 -]{1,30}$");
    private static final String APAGAR_RECURSOS = "0";
    // start_time e end_time: inicio e fim de aula da tabela da UTFPR (Horarios.INICIOS e Horarios.FINS)
    private static final Pattern RESERVATION_ID = Pattern.compile("^[0-9]{1,10}$");
    private static final Pattern TOPIC = Pattern.compile("^[A-Za-z0-9 ,.-]{1,60}$");
    private static final Pattern PARTICIPANTS = Pattern.compile("^[1-9][0-9]{0,3}$");

    // Dicionario: valores fixos (case-sensitive)
    private static final Set<String> ROLES = Set.of("user", "admin");
    private static final Set<String> ROOM_STATUS = Set.of("active", "inactive");
    private static final Set<String> SCOPES = Set.of("mine", "all");

    private static final String DADOS_SALA = "Dados da sala em formato invalido";
    private static final String SALA_NAO_ENCONTRADA = "Sala nao encontrada";
    private static final String RESERVAS_ATIVAS = "Sala possui reservas ativas";
    private static final String CAPACIDADE_ABAIXO = "Capacidade menor que participantes de reservas ativas";
    private static final String NADA_PARA_ATUALIZAR = "Nenhum dado para atualizar";
    private static final String TOKEN_FORMATO = "Token em formato invalido";
    private static final String DADOS = "Dados em formato invalido";
    private static final String DADOS_RESERVA = "Dados da reserva em formato invalido";
    private static final String RESERVA_NAO_ENCONTRADA = "Reserva nao encontrada";
    private static final String PERMISSAO = "Permissao insuficiente";
    private static final String SALA_INDISPONIVEL = "Sala indisponivel para reserva";
    private static final String FORA_FUNCIONAMENTO = "Horario fora do funcionamento da sala";
    private static final String PERIODO_OCUPADO = "Sala ja reservada no periodo solicitado";
    private static final String RESERVA_ENCERRADA = "Reserva ja encerrada";

    private static final String TOKEN_INVALIDO = "Token invalido ou expirado";
    private static final String USUARIO_NAO_ENCONTRADO = "Usuario nao encontrado";
    private static final String ULTIMO_ADMIN = "Nao e possivel remover o ultimo administrador";

    /** Interrompe a operacao com uma resposta de erro (status e message da aba de mensagens). */
    private static final class Falha extends Exception {
        final String status;

        Falha(String status, String message) {
            super(message);
            this.status = status;
        }
    }

    private static final AtomicInteger CONTADOR = new AtomicInteger();

    private final Socket socket;
    private final BancoDados banco;
    private final MonitorServidor monitor;
    private final String remoto;

    // Tokens validos usados nesta conexao; sao invalidados quando a conexao encerra
    private final Set<String> tokensDaConexao = new HashSet<>();

    public TratadorCliente(Socket socket, BancoDados banco) {
        this(socket, banco, MonitorServidor.NENHUM);
    }

    public TratadorCliente(Socket socket, BancoDados banco, MonitorServidor monitor) {
        super("Cliente-" + CONTADOR.incrementAndGet());
        this.socket = socket;
        this.banco = banco;
        this.monitor = monitor;
        this.remoto = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
    }

    /** Endereco ip:porta do cliente atendido. */
    public String getRemoto() {
        return remoto;
    }

    /** Fecha a conexao; a thread termina ao perceber o socket fechado. */
    public void encerrar() {
        try {
            socket.close();
        } catch (IOException ignored) {
            // A conexao ja estava fechada
        }
    }

    @Override
    public void run() {
        System.out.println("Nova thread de comunicacao iniciada com cliente: " + remoto);
        monitor.conexaoAberta(this);
        String motivo = "Cliente encerrou a conexao";

        try (ConexaoJson conexao = new ConexaoJson(socket, "Servidor")) {
            conexao.setOuvinte((direcao, texto) -> monitor.mensagem(this, direcao, texto));
            socket.setSoTimeout(TIMEOUT_INATIVIDADE_MS);
            while (true) {
                String linha;
                try {
                    linha = conexao.receber();
                } catch (ConexaoJson.MensagemMuitoGrandeException e) {
                    conexao.enviar(Json.resposta("error", "400", "Mensagem excede o tamanho maximo"));
                    continue;
                } catch (SocketTimeoutException e) {
                    System.out.println("Cliente " + remoto + " inativo por 300 s; encerrando a conexao.");
                    motivo = "Inativo por 300 s";
                    break;
                }
                if (linha == null) {
                    break;
                }
                conexao.enviar(processar(linha));
            }
        } catch (IOException e) {
            System.err.println("Problema de I/O com o cliente " + remoto + ": " + e.getMessage());
            motivo = socket.isClosed() ? "Conexao fechada pelo servidor" : "Erro de I/O: " + e.getMessage();
        }
        System.out.println("Conexao encerrada com cliente: " + remoto);
        encerrarSessao();
        monitor.conexaoEncerrada(this, motivo);
    }

    /**
     * Toda queda de conexao conta como logout: o token usado nesta conexao sai da whitelist.
     * Cobre fechamento do app sem logout, processo morto, erro de I/O, timeout e fechamento pelo servidor.
     */
    private void encerrarSessao() {
        for (String token : tokensDaConexao) {
            try {
                if (banco.invalidarToken(token)) {
                    System.out.println("Logout forcado do cliente " + remoto + ": token invalidado por queda de conexao.");
                }
            } catch (Exception e) {
                System.err.println("Erro ao invalidar o token do cliente " + remoto + ": " + e.getMessage());
            }
        }
        tokensDaConexao.clear();
    }

    /** Processa uma requisicao e devolve a resposta; nunca lanca excecao (protocolo 4.5). */
    JsonObject processar(String linha) {
        JsonObject requisicao;
        try {
            requisicao = Json.parseObjeto(linha);
        } catch (JsonParseException e) {
            return Json.resposta("error", "400", "Requisicao invalida");
        }

        JsonElement opElemento = requisicao.get("op");
        if (!ehString(opElemento)) {
            return Json.resposta("error", "400", "Requisicao invalida");
        }
        String op = opElemento.getAsString();
        String opResposta = op + "_response";

        try {
            return switch (op) {
                case "register" -> register(requisicao);
                case "login" -> login(requisicao);
                case "logout" -> logout(requisicao);
                case "read_user" -> readUser(requisicao);
                case "update_user" -> updateUser(requisicao);
                case "delete_user" -> deleteUser(requisicao);
                case "admin_list_users" -> adminListUsers(requisicao);
                case "admin_read_user" -> adminReadUser(requisicao);
                case "admin_update_user" -> adminUpdateUser(requisicao);
                case "admin_delete_user" -> adminDeleteUser(requisicao);
                case "create_room" -> createRoom(requisicao);
                case "list_rooms" -> listRooms(requisicao);
                case "read_room" -> readRoom(requisicao);
                case "update_room" -> updateRoom(requisicao);
                case "delete_room" -> deleteRoom(requisicao);
                case "list_reservations" -> listReservations(requisicao);
                case "check_availability" -> checkAvailability(requisicao);
                case "create_reservation" -> createReservation(requisicao);
                case "read_reservation" -> readReservation(requisicao);
                case "update_reservation" -> updateReservation(requisicao);
                case "delete_reservation" -> deleteReservation(requisicao);
                default -> Json.resposta("error", "400", "Operacao desconhecida");
            };
        } catch (Falha f) {
            return Json.resposta(opResposta, f.status, f.getMessage());
        } catch (Exception e) {
            System.err.println("Erro interno ao processar '" + op + "': " + e);
            return Json.resposta(opResposta, "500", "Erro interno do servidor");
        }
    }

    private JsonObject register(JsonObject req) throws Exception {
        String formatoInvalido = "Dados de cadastro em formato invalido";
        // Regra 2.12 (v2.9): user e email sao validados como chegaram; maiuscula nao casa com a regex e responde 400
        String email = texto(req, "email", formatoInvalido);
        String user = texto(req, "user", formatoInvalido);
        String password = texto(req, "password", formatoInvalido);
        if (!emailValido(email) || !confere(USER, user) || !confere(PASSWORD, password)) {
            throw new Falha("400", formatoInvalido);
        }

        if (!banco.cadastrar(user, email, password)) {
            throw new Falha("409", "Usuario ou email ja cadastrado");
        }
        return Json.resposta("register_response", "201", "Usuario cadastrado com sucesso");
    }

    private JsonObject login(JsonObject req) throws Exception {
        String formatoInvalido = "Email ou senha em formato invalido";
        String email = texto(req, "email", formatoInvalido);
        String password = texto(req, "password", formatoInvalido);
        if (!emailValido(email) || !confere(PASSWORD, password)) {
            throw new Falha("400", formatoInvalido);
        }

        // Ordem fixa (protocolo 3.12): formato (acima) -> credenciais -> sessao ativa. Usuario inexistente e
        // senha errada tem a mesma resposta; conferir a sessao e criar o token ficam no mesmo lock (3.11)
        BancoDados.Login login = banco.entrar(email, password);
        Usuario usuario = login.usuario();
        if (usuario == null) {
            throw new Falha("401", "Email ou senha incorretos");
        }
        String token = login.token();
        if (token == null) {
            throw new Falha("409", "Usuario ja possui sessao ativa");
        }

        tokensDaConexao.add(token);
        JsonObject resposta = Json.resposta("login_response", "200", "Login realizado com sucesso");
        resposta.addProperty("token", token);
        resposta.addProperty("role", usuario.role());
        return resposta;
    }

    private JsonObject logout(JsonObject req) throws Exception {
        String token = token(req, TOKEN_FORMATO);
        if (!banco.invalidarToken(token)) {
            throw new Falha("401", TOKEN_INVALIDO);
        }
        esquecerToken(token);
        return Json.resposta("logout_response", "200", "Logout realizado com sucesso");
    }

    private JsonObject readUser(JsonObject req) throws Exception {
        Usuario usuario = sessao(token(req, TOKEN_FORMATO));

        JsonObject resposta = Json.resposta("read_user_response", "200", "Consulta realizada com sucesso");
        resposta.addProperty("user", usuario.user());
        resposta.addProperty("email", usuario.email());
        resposta.addProperty("role", usuario.role());
        resposta.addProperty("created_at", usuario.createdAt());
        return resposta;
    }

    private JsonObject updateUser(JsonObject req) throws Exception {
        String formatoInvalido = "Dados em formato invalido";
        // O email nao pode ser alterado: a simples presenca da chave e rejeitada
        if (req.has("email")) {
            throw new Falha("400", formatoInvalido);
        }
        String token = token(req, formatoInvalido);
        String user = texto(req, "user", formatoInvalido);
        String password = texto(req, "password", formatoInvalido);
        // String vazia significa "nao alterar"
        if ((!user.isEmpty() && !confere(USER, user)) || (!password.isEmpty() && !confere(PASSWORD, password))) {
            throw new Falha("400", formatoInvalido);
        }
        // Regra 2.13 (v2.4): os dois campos vazios nao alteram nada
        if (user.isEmpty() && password.isEmpty()) {
            throw new Falha("400", NADA_PARA_ATUALIZAR);
        }

        Usuario usuario = sessao(token);
        if (!banco.atualizar(usuario.id(), user.isEmpty() ? null : user, password.isEmpty() ? null : password)) {
            throw new Falha("409", "Usuario ja esta em uso");
        }
        return Json.resposta("update_user_response", "200", "Dados atualizados com sucesso");
    }

    private JsonObject deleteUser(JsonObject req) throws Exception {
        String formatoInvalido = "Senha em formato invalido";
        // Regra 4.2 (v2.9.1): token ausente ou fora do formato tem message propria no delete_user
        String token = token(req, TOKEN_FORMATO);
        String password = texto(req, "password", formatoInvalido);
        if (!confere(PASSWORD, password)) {
            throw new Falha("400", formatoInvalido);
        }

        Usuario usuario = sessao(token);
        // Senha incorreta com token valido responde 403 e a sessao continua (protocolo 3.9)
        if (!banco.senhaConfere(usuario.id(), password)) {
            throw new Falha("403", "Senha incorreta");
        }
        if (!banco.removerUsuario(usuario.id())) {
            throw new Falha("403", ULTIMO_ADMIN);
        }
        esquecerToken(token);
        return Json.resposta("delete_user_response", "200", "Usuario removido com sucesso");
    }

    private JsonObject adminListUsers(JsonObject req) throws Exception {
        sessaoAdmin(token(req, TOKEN_FORMATO));

        // A senha nunca e devolvida
        JsonArray lista = new JsonArray();
        for (Usuario usuario : banco.listarUsuarios()) {
            JsonObject item = new JsonObject();
            item.addProperty("user", usuario.user());
            item.addProperty("email", usuario.email());
            item.addProperty("role", usuario.role());
            lista.add(item);
        }
        JsonObject resposta = Json.resposta("admin_list_users_response", "200", "Consulta realizada com sucesso");
        resposta.addProperty("count", String.valueOf(lista.size()));
        resposta.add("users", lista);
        return resposta;
    }

    private JsonObject adminReadUser(JsonObject req) throws Exception {
        String formatoInvalido = "Dados em formato invalido";
        String token = token(req, formatoInvalido);
        String alvo = texto(req, "target_user", formatoInvalido);
        if (!confere(USER, alvo)) {
            throw new Falha("400", formatoInvalido);
        }

        sessaoAdmin(token);
        Usuario usuario = banco.buscarPorUser(alvo);
        if (usuario == null) {
            throw new Falha("404", USUARIO_NAO_ENCONTRADO);
        }
        JsonObject resposta = Json.resposta("admin_read_user_response", "200", "Consulta realizada com sucesso");
        resposta.addProperty("user", usuario.user());
        resposta.addProperty("email", usuario.email());
        resposta.addProperty("role", usuario.role());
        resposta.addProperty("created_at", usuario.createdAt());
        return resposta;
    }

    private JsonObject adminUpdateUser(JsonObject req) throws Exception {
        String formatoInvalido = "Dados em formato invalido";
        // Mesmas regras do update_user: o email nao pode ser alterado
        if (req.has("email")) {
            throw new Falha("400", formatoInvalido);
        }
        String token = token(req, formatoInvalido);
        String alvo = texto(req, "target_user", formatoInvalido);
        String user = texto(req, "user", formatoInvalido);
        String password = texto(req, "password", formatoInvalido);
        String role = texto(req, "role", formatoInvalido);
        // String vazia significa "nao alterar"
        if (!confere(USER, alvo)
                || (!user.isEmpty() && !confere(USER, user))
                || (!password.isEmpty() && !confere(PASSWORD, password))
                || (!role.isEmpty() && !ROLES.contains(role))) {
            throw new Falha("400", formatoInvalido);
        }
        // Regra 2.13 (v2.4): os tres campos vazios nao alteram nada
        if (user.isEmpty() && password.isEmpty() && role.isEmpty()) {
            throw new Falha("400", NADA_PARA_ATUALIZAR);
        }

        sessaoAdmin(token);
        switch (banco.atualizarComoAdmin(alvo, vazioComoNulo(user), vazioComoNulo(password), vazioComoNulo(role))) {
            case NAO_ENCONTRADO -> throw new Falha("404", USUARIO_NAO_ENCONTRADO);
            case ULTIMO_ADMIN -> throw new Falha("403", ULTIMO_ADMIN);
            case USER_EM_USO -> throw new Falha("409", "Usuario ja esta em uso");
            case OK -> {
            }
        }
        return Json.resposta("admin_update_user_response", "200", "Dados atualizados com sucesso");
    }

    private JsonObject adminDeleteUser(JsonObject req) throws Exception {
        String formatoInvalido = "Dados em formato invalido";
        String token = token(req, formatoInvalido);
        String alvo = texto(req, "target_user", formatoInvalido);
        if (!confere(USER, alvo)) {
            throw new Falha("400", formatoInvalido);
        }

        Usuario autor = sessaoAdmin(token);
        switch (banco.removerComoAdmin(alvo)) {
            case NAO_ENCONTRADO -> throw new Falha("404", USUARIO_NAO_ENCONTRADO);
            case ULTIMO_ADMIN -> throw new Falha("403", ULTIMO_ADMIN);
            default -> {
            }
        }
        // O admin removeu a propria conta: o token ja foi invalidado junto
        if (autor.user().equals(alvo)) {
            esquecerToken(token);
        }
        return Json.resposta("admin_delete_user_response", "200", "Usuario removido com sucesso");
    }

    private JsonObject createRoom(JsonObject req) throws Exception {
        String formatoInvalido = DADOS_SALA;
        String token = token(req, formatoInvalido);
        String name = texto(req, "name", formatoInvalido);
        String capacity = texto(req, "capacity", formatoInvalido);
        String location = texto(req, "location", formatoInvalido);
        // resources e obrigatorio no create_room (pode ser []); cada item com a regex e diferente de "0" (regra 9.7)
        List<String> resources = recursos(req, formatoInvalido);
        if (resources == null) {
            throw new Falha("400", formatoInvalido);
        }
        // slots e obrigatorio, com pelo menos um horario e sem repetir (protocolo 8.2)
        List<String> slots = slots(req, formatoInvalido);
        if (slots.isEmpty()) {
            throw new Falha("400", formatoInvalido);
        }
        // Em criacao, "" e invalido (protocolo 2.11): as regex ja exigem pelo menos 1 caractere
        if (!confere(NAME, name) || !confere(CAPACITY, capacity) || !confere(LOCATION, location)) {
            throw new Falha("400", formatoInvalido);
        }

        sessaoAdmin(token);
        Long roomId = banco.criarSala(name, Integer.parseInt(capacity), location, resources, slots);
        if (roomId == null) {
            throw new Falha("409", "Sala ja cadastrada");
        }
        JsonObject resposta = Json.resposta("create_room_response", "201", "Sala cadastrada com sucesso");
        resposta.addProperty("room_id", String.valueOf(roomId));
        return resposta;
    }

    private JsonObject listRooms(JsonObject req) throws Exception {
        String formatoInvalido = "Filtros em formato invalido";
        String token = token(req, formatoInvalido);
        String date = opcional(req, "date", formatoInvalido);
        String startTime = opcional(req, "start_time", formatoInvalido);
        String endTime = opcional(req, "end_time", formatoInvalido);
        String minCapacity = opcional(req, "min_capacity", formatoInvalido);
        // date, start_time e end_time vem juntos ou nenhum deles
        int trio = (date == null ? 0 : 1) + (startTime == null ? 0 : 1) + (endTime == null ? 0 : 1);
        if ((trio != 0 && trio != 3) || (minCapacity != null && !confere(CAPACITY, minCapacity))) {
            throw new Falha("400", formatoInvalido);
        }
        // Com o trio: data existente; inicio e fim de aula da UTFPR, com o fim depois do inicio (protocolo 8.3)
        LocalDate data = trio == 3 ? data(date, formatoInvalido) : null;
        if (trio == 3 && !Horarios.periodoValido(startTime, endTime)) {
            throw new Falha("400", formatoInvalido);
        }

        sessao(token);
        JsonArray lista = new JsonArray();
        for (Sala sala : banco.listarSalas(minCapacity == null ? null : Integer.parseInt(minCapacity))) {
            // available so aparece quando o trio de horario e enviado
            String available = trio == 3 ? String.valueOf(banco.disponivel(sala, data, startTime, endTime)) : null;
            lista.add(salaJson(new JsonObject(), sala, available));
        }
        JsonObject resposta = Json.resposta("list_rooms_response", "200", "Consulta realizada com sucesso");
        resposta.addProperty("count", String.valueOf(lista.size()));
        resposta.add("rooms", lista);
        return resposta;
    }

    private JsonObject readRoom(JsonObject req) throws Exception {
        String formatoInvalido = "Dados em formato invalido";
        String token = token(req, formatoInvalido);
        // Regra 9.16 (v2.11): room_id e opcional. Ausente = todas as salas; enviado precisa ser valido ("" ou
        // null -> 400, como qualquer filtro opcional, regra 2.14)
        String roomId = opcional(req, "room_id", formatoInvalido);
        // date e opcional; com ele a resposta traz a agenda do dia (protocolo 8.5)
        String date = opcional(req, "date", formatoInvalido);
        if (roomId != null && !confere(ROOM_ID, roomId)) {
            throw new Falha("400", formatoInvalido);
        }
        LocalDate data = date == null ? null : data(date, formatoInvalido);

        Usuario usuario = sessao(token);
        if (roomId == null) {
            return todasAsSalas(token, usuario, date, data);
        }
        Sala sala = banco.buscarSala(Long.parseLong(roomId));
        if (sala == null) {
            throw new Falha("404", SALA_NAO_ENCONTRADA);
        }
        JsonObject resposta = salaJson(Json.resposta("read_room_response", "200", "Consulta realizada com sucesso"),
                sala, null);
        if (data != null) {
            resposta.addProperty("date", date);
            resposta.add("agenda", agenda(sala, data, usuario, banco.tokenEhAdmin(token)));
        }
        return resposta;
    }

    /**
     * read_room sem room_id (regra 9.16, v2.11): todas as salas em count + rooms, na ordem do list_rooms, e nunca
     * 404. Com date, a resposta repete o date e cada sala traz a sua agenda do dia (vazia se nao funciona nele).
     */
    private JsonObject todasAsSalas(String token, Usuario usuario, String date, LocalDate data) throws Exception {
        boolean admin = banco.tokenEhAdmin(token);
        JsonArray lista = new JsonArray();
        for (Sala sala : banco.listarSalas(null)) {
            JsonObject item = salaJson(new JsonObject(), sala, null);
            if (data != null) {
                item.add("agenda", agenda(sala, data, usuario, admin));
            }
            lista.add(item);
        }
        JsonObject resposta = Json.resposta("read_room_response", "200", "Consulta realizada com sucesso");
        if (data != null) {
            resposta.addProperty("date", date);
        }
        resposta.addProperty("count", String.valueOf(lista.size()));
        resposta.add("rooms", lista);
        return resposta;
    }

    /**
     * Agenda do read_room (protocolo 8.5): um item por horario da sala no dia da semana da data, na ordem da tabela.
     * Horario com reserva ou sala inactive fica "indisponivel"; o reservado traz quem reservou (user), e o
     * reservation_id so vai para o admin (whitelist) e para o dono da reserva. Domingo ou dia sem aula: lista vazia.
     */
    private JsonArray agenda(Sala sala, LocalDate data, Usuario leitor, boolean admin) throws Exception {
        List<ReservaDoDia> reservas = banco.reservasDoDia(sala.id(), data.toString());
        JsonArray agenda = new JsonArray();
        for (String slot : Horarios.slotsDoDia(sala.slots(), Horarios.diaDaSemana(data))) {
            String inicio = Horarios.inicio(Horarios.aula(slot));
            String fim = Horarios.fim(Horarios.aula(slot));
            // Mesma regra de conflito das reservas (5.4): a reserva ocupa a aula se os intervalos se sobrepoem
            ReservaDoDia reserva = reservas.stream()
                    .filter(r -> r.startTime().compareTo(fim) < 0 && r.endTime().compareTo(inicio) > 0)
                    .findFirst().orElse(null);
            JsonObject item = new JsonObject();
            item.addProperty("slot", slot);
            item.addProperty("start_time", inicio);
            item.addProperty("end_time", fim);
            item.addProperty("slot_status",
                    reserva == null && "active".equals(sala.roomStatus()) ? "livre" : "indisponivel");
            if (reserva != null) {
                item.addProperty("user", reserva.user());
                if (admin || reserva.usuarioId() == leitor.id()) {
                    item.addProperty("reservation_id", String.valueOf(reserva.id()));
                }
            }
            agenda.add(item);
        }
        return agenda;
    }

    private JsonObject updateRoom(JsonObject req) throws Exception {
        String formatoInvalido = DADOS_SALA;
        String token = token(req, formatoInvalido);
        String roomId = texto(req, "room_id", formatoInvalido);
        String name = texto(req, "name", formatoInvalido);
        String capacity = texto(req, "capacity", formatoInvalido);
        String location = texto(req, "location", formatoInvalido);
        String roomStatus = texto(req, "room_status", formatoInvalido);
        // Regra 9.7 (v2.9): resources ausente ou [] mantem a lista, ["0"] apaga todos, lista nova substitui.
        // apagarRecursos vira a lista vazia gravada no banco; null = nao alterar
        List<String> resources;
        if (apagarRecursos(req)) {
            resources = List.of();
        } else {
            resources = recursos(req, formatoInvalido);
            if (resources != null && resources.isEmpty()) {
                resources = null;
            }
        }
        // slots ausente ou [] mantem os horarios (protocolo 8.7)
        List<String> slots = req.has("slots") ? slots(req, formatoInvalido) : List.of();
        // String vazia significa "nao alterar"
        if (!confere(ROOM_ID, roomId)
                || (!name.isEmpty() && !confere(NAME, name))
                || (!capacity.isEmpty() && !confere(CAPACITY, capacity))
                || (!location.isEmpty() && !confere(LOCATION, location))
                || (!roomStatus.isEmpty() && !ROOM_STATUS.contains(roomStatus))) {
            throw new Falha("400", formatoInvalido);
        }
        // Regra 2.13 (v2.9): tudo vazio ("" e listas ausentes ou []) nao altera nada; ultimo passo do 400
        if (name.isEmpty() && capacity.isEmpty() && location.isEmpty() && roomStatus.isEmpty()
                && resources == null && slots.isEmpty()) {
            throw new Falha("400", NADA_PARA_ATUALIZAR);
        }

        sessaoAdmin(token);
        BancoDados.AlteracaoSala alteracao = new BancoDados.AlteracaoSala(vazioComoNulo(name),
                capacity.isEmpty() ? null : Integer.parseInt(capacity), vazioComoNulo(location), resources,
                vazioComoNulo(roomStatus), slots.isEmpty() ? null : slots);
        // Ordem da secao 4: 404 -> 409 nome ja cadastrado -> 409 capacidade abaixo de reserva ativa.
        // Regra 5.5: mesmo lock da sala das reservas, para nenhuma reserva nova entrar durante a checagem
        long id = Long.parseLong(roomId);
        switch (LocksSalas.comLock(id, () -> banco.atualizarSala(id, alteracao))) {
            case NAO_ENCONTRADO -> throw new Falha("404", SALA_NAO_ENCONTRADA);
            case NOME_EM_USO -> throw new Falha("409", "Sala ja cadastrada");
            // Regra 9.6 (v2.9): capacity menor que os participants de uma reserva ativa
            case RESERVAS_ATIVAS -> throw new Falha("409", CAPACIDADE_ABAIXO);
            default -> {
            }
        }
        return Json.resposta("update_room_response", "200", "Sala atualizada com sucesso");
    }

    private JsonObject deleteRoom(JsonObject req) throws Exception {
        String formatoInvalido = "Dados em formato invalido";
        String token = token(req, formatoInvalido);
        String roomId = texto(req, "room_id", formatoInvalido);
        if (!confere(ROOM_ID, roomId)) {
            throw new Falha("400", formatoInvalido);
        }

        sessaoAdmin(token);
        // Regra 5.5: mesmo lock da sala das reservas
        long id = Long.parseLong(roomId);
        switch (LocksSalas.comLock(id, () -> banco.removerSala(id))) {
            case NAO_ENCONTRADO -> throw new Falha("404", SALA_NAO_ENCONTRADA);
            case RESERVAS_ATIVAS -> throw new Falha("409", RESERVAS_ATIVAS);
            default -> {
            }
        }
        return Json.resposta("delete_room_response", "200", "Sala removida com sucesso");
    }

    private JsonObject listReservations(JsonObject req) throws Exception {
        String formatoInvalido = "Filtros em formato invalido";
        String token = token(req, formatoInvalido);
        String scope = opcional(req, "scope", formatoInvalido);
        String date = opcional(req, "date", formatoInvalido);
        String roomId = opcional(req, "room_id", formatoInvalido);
        if ((scope != null && !SCOPES.contains(scope))
                || (roomId != null && !confere(ROOM_ID, roomId))) {
            throw new Falha("400", formatoInvalido);
        }
        // Regra 9.2: a data do filtro tambem precisa existir no calendario (2026-02-30 -> 400)
        if (date != null) {
            data(date, formatoInvalido);
        }

        Usuario usuario = sessao(token);
        // Sem scope vale "mine"; "all" e so para admin (whitelist, protocolo 3.14)
        boolean todas = "all".equals(scope);
        if (todas && !banco.tokenEhAdmin(token)) {
            throw new Falha("403", "Permissao insuficiente");
        }
        JsonArray lista = new JsonArray();
        for (BancoDados.Reserva reserva : banco.listarReservas(todas ? null : usuario.id(), date,
                roomId == null ? null : Long.parseLong(roomId))) {
            JsonObject item = new JsonObject();
            item.addProperty("reservation_id", String.valueOf(reserva.id()));
            item.addProperty("room_id", String.valueOf(reserva.roomId()));
            item.addProperty("name", reserva.roomName());
            item.addProperty("user", reserva.user());
            item.addProperty("date", reserva.date());
            item.addProperty("start_time", reserva.startTime());
            item.addProperty("end_time", reserva.endTime());
            item.addProperty("topic", reserva.topic());
            item.addProperty("participants", String.valueOf(reserva.participants()));
            lista.add(item);
        }
        JsonObject resposta = Json.resposta("list_reservations_response", "200", "Consulta realizada com sucesso");
        resposta.addProperty("count", String.valueOf(lista.size()));
        resposta.add("reservations", lista);
        return resposta;
    }

    /**
     * check_availability (informativo, regra 5.2): diz se a sala esta livre no periodo, sem reservar nada.
     * Sala inactive, aula fora do funcionamento (regra 8.4) ou periodo ocupado (5.4) respondem "available" "false".
     * Datas passadas sao aceitas (9.4); fim <= inicio e 400 (9.11).
     */
    private JsonObject checkAvailability(JsonObject req) throws Exception {
        String token = token(req, DADOS);
        String roomId = texto(req, "room_id", DADOS);
        String date = texto(req, "date", DADOS);
        String startTime = texto(req, "start_time", DADOS);
        String endTime = texto(req, "end_time", DADOS);
        if (!confere(ROOM_ID, roomId)) {
            throw new Falha("400", DADOS);
        }
        LocalDate data = data(date, DADOS);
        // Protocolo 8.3 e 9.11: inicio e fim de aula da UTFPR, com o fim depois do inicio
        if (!Horarios.periodoValido(startTime, endTime)) {
            throw new Falha("400", DADOS);
        }

        sessao(token);
        Sala sala = banco.buscarSala(Long.parseLong(roomId));
        if (sala == null) {
            throw new Falha("404", SALA_NAO_ENCONTRADA);
        }
        JsonObject resposta = Json.resposta("check_availability_response", "200", "Consulta realizada com sucesso");
        resposta.addProperty("room_id", roomId);
        resposta.addProperty("date", date);
        resposta.addProperty("start_time", startTime);
        resposta.addProperty("end_time", endTime);
        resposta.addProperty("available", String.valueOf(banco.disponivel(sala, data, startTime, endTime)));
        return resposta;
    }

    /**
     * create_reservation. Ordem da secao 4: formato (inclui data existente, fim <= inicio e inicio no passado,
     * regras 8.3, 9.2, 9.3) -> 401 -> 404 sala -> 400 participants > capacity -> 409 sala inactive -> 409 fora do
     * funcionamento -> 409 periodo ocupado -> grava. Do 404 em diante tudo acontece com o lock da sala (regra 5.1):
     * com pedidos simultaneos, o primeiro recebe 201 e o segundo ja ve a reserva gravada e recebe 409 (5.3).
     */
    private JsonObject createReservation(JsonObject req) throws Exception {
        String token = token(req, DADOS_RESERVA);
        String roomId = texto(req, "room_id", DADOS_RESERVA);
        String date = texto(req, "date", DADOS_RESERVA);
        String startTime = texto(req, "start_time", DADOS_RESERVA);
        String endTime = texto(req, "end_time", DADOS_RESERVA);
        String topic = texto(req, "topic", DADOS_RESERVA);
        String participants = texto(req, "participants", DADOS_RESERVA);
        if (!confere(ROOM_ID, roomId) || !confere(TOPIC, topic) || !confere(PARTICIPANTS, participants)) {
            throw new Falha("400", DADOS_RESERVA);
        }
        LocalDate data = data(date, DADOS_RESERVA);
        if (!Horarios.periodoValido(startTime, endTime)) {
            throw new Falha("400", DADOS_RESERVA);
        }
        // Regra 9.3: passado e date + start_time; hoje e aceito, mas so numa aula que ainda nao comecou
        if (jaComecou(data, startTime)) {
            throw new Falha("400", DADOS_RESERVA);
        }

        Usuario usuario = sessao(token);
        long salaId = Long.parseLong(roomId);
        int pessoas = Integer.parseInt(participants);
        long reservationId = LocksSalas.comLock(salaId, () -> {
            Sala sala = banco.buscarSala(salaId);
            if (sala == null) {
                throw new Falha("404", SALA_NAO_ENCONTRADA);
            }
            if (pessoas > sala.capacity()) {
                throw new Falha("400", DADOS_RESERVA);
            }
            verificarHorarioDaSala(sala, data, startTime, endTime, null);
            return banco.criarReserva(salaId, usuario.id(), date, startTime, endTime, topic, pessoas);
        });
        System.out.println("Reserva " + reservationId + " criada: sala " + roomId + ", " + date + " " + startTime + "-"
                + endTime + ", por " + usuario.user() + ".");
        JsonObject resposta = Json.resposta("create_reservation_response", "201", "Reserva realizada com sucesso");
        resposta.addProperty("reservation_id", String.valueOf(reservationId));
        return resposta;
    }

    /** read_reservation: o dono ou um admin (whitelist) le a reserva; 404 antes do 403 (secao 4). */
    private JsonObject readReservation(JsonObject req) throws Exception {
        String token = token(req, DADOS);
        String reservationId = texto(req, "reservation_id", DADOS);
        if (!confere(RESERVATION_ID, reservationId)) {
            throw new Falha("400", DADOS);
        }

        Usuario usuario = sessao(token);
        ReservaCompleta reserva = banco.buscarReserva(Long.parseLong(reservationId));
        if (reserva == null) {
            throw new Falha("404", RESERVA_NAO_ENCONTRADA);
        }
        if (reserva.usuarioId() != usuario.id() && !banco.tokenEhAdmin(token)) {
            throw new Falha("403", PERMISSAO);
        }
        JsonObject resposta = Json.resposta("read_reservation_response", "200", "Consulta realizada com sucesso");
        resposta.addProperty("reservation_id", String.valueOf(reserva.id()));
        resposta.addProperty("room_id", String.valueOf(reserva.roomId()));
        resposta.addProperty("name", reserva.roomName());
        resposta.addProperty("user", reserva.user());
        resposta.addProperty("date", reserva.date());
        resposta.addProperty("start_time", reserva.startTime());
        resposta.addProperty("end_time", reserva.endTime());
        resposta.addProperty("topic", reserva.topic());
        resposta.addProperty("participants", String.valueOf(reserva.participants()));
        resposta.addProperty("created_at", reserva.createdAt());
        return resposta;
    }

    /**
     * update_reservation (v2.10). Ordem da secao 4:
     * 400 de formato (campos com "" = manter; room_id e date opcionais, ausentes ou "" = manter, regra 9.10; data
     * inexistente; fim <= inicio quando os dois vem; por ultimo "Nenhum dado para atualizar", 2.13) -> 401 ->
     * 404 da reserva -> 404 da sala de destino -> 403 (so o dono, inclusive para o admin, 9.9) -> 409 "Reserva ja
     * encerrada" -> 400 do registro (participants > capacity da sala de destino; horario resultante com fim <=
     * inicio; inicio no passado quando sala, dia ou inicio mudam; fim resultante no passado, 9.3) -> 409 sala de
     * destino inactive -> 409 fora do funcionamento -> 409 periodo ocupado (sem contar a propria reserva, 9.13) ->
     * grava. Os 409 so sao avaliados quando sala, dia ou horario mudam (9.5).
     * Do 404 em diante, com o lock da sala da reserva e, na troca de sala, tambem o da sala de destino, em ordem
     * crescente de room_id (5.6): o horario antigo e liberado no mesmo UPDATE que grava o novo.
     */
    private JsonObject updateReservation(JsonObject req) throws Exception {
        String token = token(req, DADOS_RESERVA);
        String reservationId = texto(req, "reservation_id", DADOS_RESERVA);
        String startTime = texto(req, "start_time", DADOS_RESERVA);
        String endTime = texto(req, "end_time", DADOS_RESERVA);
        String topic = texto(req, "topic", DADOS_RESERVA);
        String participants = texto(req, "participants", DADOS_RESERVA);
        // Regra 9.10 (v2.10): room_id e date sao opcionais; ausentes ou "" = nao alterar; null ou outro tipo -> 400
        String roomId = vazioComoNulo(Objects.requireNonNullElse(opcional(req, "room_id", DADOS_RESERVA), ""));
        String date = vazioComoNulo(Objects.requireNonNullElse(opcional(req, "date", DADOS_RESERVA), ""));
        // String vazia significa "nao alterar" (2.11); preenchido, segue o dicionario
        if (!confere(RESERVATION_ID, reservationId)
                || (roomId != null && !confere(ROOM_ID, roomId))
                || (!startTime.isEmpty() && !Horarios.INICIOS.contains(startTime))
                || (!endTime.isEmpty() && !Horarios.FINS.contains(endTime))
                || (!topic.isEmpty() && !confere(TOPIC, topic))
                || (!participants.isEmpty() && !confere(PARTICIPANTS, participants))) {
            throw new Falha("400", DADOS_RESERVA);
        }
        // Regra 9.2: a data nova tambem precisa existir no calendario
        LocalDate novaData = date == null ? null : data(date, DADOS_RESERVA);
        // Regra 9.11 / secao 4 passo 2: com os dois horarios na requisicao, o fim precisa vir depois do inicio
        if (!startTime.isEmpty() && !endTime.isEmpty() && !Horarios.periodoValido(startTime, endTime)) {
            throw new Falha("400", DADOS_RESERVA);
        }
        // Regra 2.13: os seis campos vazios (room_id e date ausentes ou "") nao alteram nada; ultimo passo do 400
        if (startTime.isEmpty() && endTime.isEmpty() && topic.isEmpty() && participants.isEmpty()
                && roomId == null && date == null) {
            throw new Falha("400", NADA_PARA_ATUALIZAR);
        }

        Usuario usuario = sessao(token);
        long id = Long.parseLong(reservationId);
        Long salaNova = roomId == null ? null : Long.parseLong(roomId);
        // Sala, dia ou horario mudando: reavalia inactive, funcionamento e conflito (regra 9.5)
        boolean mudaHorario = !startTime.isEmpty() || !endTime.isEmpty() || salaNova != null || novaData != null;
        while (true) {
            ReservaCompleta antes = banco.buscarReserva(id);
            if (antes == null) {
                throw new Falha("404", RESERVA_NAO_ENCONTRADA);
            }
            long origem = antes.roomId();
            long destino = salaNova == null ? origem : salaNova;
            boolean gravou = LocksSalas.comLocks(origem, destino, () -> {
                // Relida com o lock: outra thread pode ter cancelado ou alterado a reserva antes de pegarmos o lock
                ReservaCompleta reserva = banco.buscarReserva(id);
                if (reserva == null) {
                    throw new Falha("404", RESERVA_NAO_ENCONTRADA);
                }
                if (reserva.roomId() != origem) {
                    // A reserva mudou de sala enquanto esperavamos: pega os locks certos e tenta de novo
                    return false;
                }
                Sala sala = banco.buscarSala(destino);
                if (sala == null) {
                    throw new Falha("404", SALA_NAO_ENCONTRADA);
                }
                if (reserva.usuarioId() != usuario.id()) {
                    throw new Falha("403", PERMISSAO);
                }
                if (!BancoDados.reservaAtiva(reserva.date(), reserva.endTime())) {
                    throw new Falha("409", RESERVA_ENCERRADA);
                }
                LocalDate data = novaData == null ? LocalDate.parse(reserva.date()) : novaData;
                String novoInicio = startTime.isEmpty() ? reserva.startTime() : startTime;
                String novoFim = endTime.isEmpty() ? reserva.endTime() : endTime;
                int pessoas = participants.isEmpty() ? reserva.participants() : Integer.parseInt(participants);
                // Regra 9.3: inicio resultante no passado so conta quando sala, dia ou inicio mudam (encurtar ou
                // mudar so o topico de uma reserva em andamento continua valido); fim resultante no passado, sempre
                boolean mudaInicio = !startTime.isEmpty() || novaData != null || salaNova != null;
                if (pessoas > sala.capacity()
                        || !Horarios.periodoValido(novoInicio, novoFim)
                        || (mudaInicio && jaComecou(data, novoInicio))
                        || jaComecou(data, novoFim)) {
                    throw new Falha("400", DADOS_RESERVA);
                }
                if (mudaHorario) {
                    verificarHorarioDaSala(sala, data, novoInicio, novoFim, reserva.id());
                }
                banco.atualizarReserva(id, destino, data.toString(), novoInicio, novoFim,
                        topic.isEmpty() ? reserva.topic() : topic, pessoas);
                return true;
            });
            if (gravou) {
                break;
            }
        }
        return Json.resposta("update_reservation_response", "200", "Reserva atualizada com sucesso");
    }

    /**
     * delete_reservation: cancela a reserva e libera a sala na hora. O dono cancela as proprias; o admin (whitelist)
     * cancela qualquer uma (3.14). Ordem: 400 -> 401 -> 404 -> 403 -> 409 "Reserva ja encerrada".
     */
    private JsonObject deleteReservation(JsonObject req) throws Exception {
        String token = token(req, DADOS);
        String reservationId = texto(req, "reservation_id", DADOS);
        if (!confere(RESERVATION_ID, reservationId)) {
            throw new Falha("400", DADOS);
        }

        Usuario usuario = sessao(token);
        long id = Long.parseLong(reservationId);
        ReservaCompleta antes = banco.buscarReserva(id);
        if (antes == null) {
            throw new Falha("404", RESERVA_NAO_ENCONTRADA);
        }
        boolean admin = banco.tokenEhAdmin(token);
        LocksSalas.comLock(antes.roomId(), () -> {
            ReservaCompleta reserva = banco.buscarReserva(id);
            if (reserva == null) {
                throw new Falha("404", RESERVA_NAO_ENCONTRADA);
            }
            if (reserva.usuarioId() != usuario.id() && !admin) {
                throw new Falha("403", PERMISSAO);
            }
            if (!BancoDados.reservaAtiva(reserva.date(), reserva.endTime())) {
                throw new Falha("409", RESERVA_ENCERRADA);
            }
            banco.apagarReserva(id);
            return null;
        });
        return Json.resposta("delete_reservation_response", "200", "Reserva cancelada com sucesso");
    }

    /**
     * 409 da reserva, na ordem da secao 4 (regra 8.4): sala inactive -> alguma aula do periodo fora dos slots da
     * sala nesse dia da semana (domingo nunca) -> conflito com outra reserva (5.4). ignorarId: a propria reserva.
     * Chamado com o lock da sala.
     */
    private void verificarHorarioDaSala(Sala sala, LocalDate data, String inicio, String fim, Long ignorarId)
            throws Exception {
        if (!"active".equals(sala.roomStatus())) {
            throw new Falha("409", SALA_INDISPONIVEL);
        }
        if (!Horarios.dentroDoFuncionamento(sala.slots(), data, inicio, fim)) {
            throw new Falha("409", FORA_FUNCIONAMENTO);
        }
        if (banco.conflito(sala.id(), data.toString(), inicio, fim, ignorarId)) {
            throw new Falha("409", PERIODO_OCUPADO);
        }
    }

    /** Regra 9.3: a aula que comeca em date + inicio ja comecou (hora do servidor, America/Sao_Paulo). */
    private static boolean jaComecou(LocalDate data, String inicio) {
        return !LocalDateTime.of(data, LocalTime.parse(inicio)).isAfter(BancoDados.agoraServidor());
    }

    /** Campos da sala na ordem do protocolo; available so entra quando informado (list_rooms com o trio). */
    private static JsonObject salaJson(JsonObject destino, Sala sala, String available) {
        destino.addProperty("room_id", String.valueOf(sala.id()));
        destino.addProperty("name", sala.name());
        destino.addProperty("capacity", String.valueOf(sala.capacity()));
        destino.addProperty("location", sala.location());
        JsonArray resources = new JsonArray();
        sala.resources().forEach(resources::add);
        destino.add("resources", resources);
        destino.addProperty("room_status", sala.roomStatus());
        JsonArray slots = new JsonArray();
        sala.slots().forEach(slots::add);
        destino.add("slots", slots);
        if (available != null) {
            destino.addProperty("available", available);
        }
        return destino;
    }

    /**
     * resources: ausente devolve null (quem chama decide: obrigatorio no create_room, "nao alterar" no update_room).
     * Presente, precisa ser array (null ou outro tipo responde 400) de strings com a regex do dicionario e
     * diferentes de "0" (regra 9.7).
     */
    private static List<String> recursos(JsonObject req, String formatoInvalido) throws Falha {
        if (!req.has("resources")) {
            return null;
        }
        JsonElement valor = req.get("resources");
        if (!valor.isJsonArray()) {
            throw new Falha("400", formatoInvalido);
        }
        List<String> recursos = new ArrayList<>();
        for (JsonElement item : valor.getAsJsonArray()) {
            if (!ehString(item) || !confere(RESOURCE, item.getAsString())
                    || APAGAR_RECURSOS.equals(item.getAsString())) {
                throw new Falha("400", formatoInvalido);
            }
            recursos.add(item.getAsString());
        }
        return recursos;
    }

    /** update_room com resources ["0"] (lista so com o item "0"): apaga todos os recursos (regra 9.7). */
    private static boolean apagarRecursos(JsonObject req) {
        JsonElement valor = req.get("resources");
        return valor != null && valor.isJsonArray() && valor.getAsJsonArray().size() == 1
                && ehString(valor.getAsJsonArray().get(0))
                && APAGAR_RECURSOS.equals(valor.getAsJsonArray().get(0).getAsString());
    }

    /**
     * slots: array de strings no codigo da UTFPR (regex do dicionario, ex.: "2M1"), sem repetir (protocolo 8.2).
     * Ausente, nulo, de outro tipo, com item invalido ou repetido responde 400. Pode voltar vazio: quem chama decide.
     */
    private static List<String> slots(JsonObject req, String formatoInvalido) throws Falha {
        JsonElement valor = req.get("slots");
        if (valor == null || !valor.isJsonArray()) {
            throw new Falha("400", formatoInvalido);
        }
        Set<String> slots = new HashSet<>();
        for (JsonElement item : valor.getAsJsonArray()) {
            if (!ehString(item) || !Horarios.valido(item.getAsString()) || !slots.add(item.getAsString())) {
                throw new Falha("400", formatoInvalido);
            }
        }
        return slots.stream().sorted(Horarios.ORDEM).toList();
    }

    /** Data no formato do dicionario e existente no calendario (a regex aceita "2026-02-30"); senao 400. */
    private static LocalDate data(String date, String formatoInvalido) throws Falha {
        if (!confere(DATE, date)) {
            throw new Falha("400", formatoInvalido);
        }
        try {
            return LocalDate.parse(date);
        } catch (DateTimeParseException e) {
            throw new Falha("400", formatoInvalido);
        }
    }

    /**
     * Le o token da requisicao. Regras 2.10 e 4.2 (v2.9/v2.9.1): token ausente, nulo, de outro tipo ou fora do
     * formato responde 400 com a message de formato da operacao ("Token em formato invalido" nas que a tem).
     * O 401 fica so para token sem sessao ativa (regra 3.9).
     */
    private static String token(JsonObject req, String formatoInvalido) throws Falha {
        String token = texto(req, "token", formatoInvalido);
        if (!confere(TOKEN, token)) {
            throw new Falha("400", formatoInvalido);
        }
        return token;
    }

    /** Dono do token, renovando sua validade; token inexistente, expirado ou invalidado responde 401. */
    private Usuario sessao(String token) throws Exception {
        Usuario usuario = banco.usuarioDoToken(token);
        if (usuario == null) {
            throw new Falha("401", TOKEN_INVALIDO);
        }
        // Um token valido pode chegar por uma conexao nova (ex.: cliente reconectou); passa a ser desta
        tokensDaConexao.add(token);
        return usuario;
    }

    /**
     * Dono de um token de administrador. Protocolo 3.14: so a whitelist de admin libera a operacao;
     * token valido que esta so na lista de usuarios comuns responde 403.
     */
    private Usuario sessaoAdmin(String token) throws Exception {
        Usuario usuario = sessao(token);
        if (!banco.tokenEhAdmin(token)) {
            throw new Falha("403", "Permissao insuficiente");
        }
        return usuario;
    }

    /** O token ja foi invalidado pela propria operacao; nada a fazer quando a conexao cair. */
    private void esquecerToken(String token) {
        tokensDaConexao.remove(token);
    }

    /** Campo opcional: ausente devolve null; presente precisa ser string (null ou outro tipo responde 400). */
    private static String opcional(JsonObject req, String chave, String formatoInvalido) throws Falha {
        return req.has(chave) ? texto(req, chave, formatoInvalido) : null;
    }

    /** Campo obrigatorio do tipo string; ausente, nulo ou de outro tipo responde 400 (protocolo 2.10). */
    private static String texto(JsonObject req, String chave, String formatoInvalido) throws Falha {
        JsonElement valor = req.get(chave);
        if (!ehString(valor)) {
            throw new Falha("400", formatoInvalido);
        }
        return valor.getAsString();
    }

    private static boolean ehString(JsonElement valor) {
        return valor != null && valor.isJsonPrimitive() && valor.getAsJsonPrimitive().isString();
    }

    private static boolean confere(Pattern formato, String valor) {
        return formato.matcher(valor).matches();
    }

    /** Email com a regex do dicionario e no maximo 100 caracteres (v2.9.1). */
    private static boolean emailValido(String email) {
        return email.length() <= EMAIL_MAXIMO && confere(EMAIL, email);
    }

    /** Em atualizacao, "" significa "nao alterar" (protocolo 2.11); o banco recebe null nesse caso. */
    private static String vazioComoNulo(String valor) {
        return valor.isEmpty() ? null : valor;
    }
}
