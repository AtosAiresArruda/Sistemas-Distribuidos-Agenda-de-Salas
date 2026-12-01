package br.edu.utfpr.sd.servidor;

import br.edu.utfpr.sd.comum.Horarios;
import br.edu.utfpr.sd.comum.Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * Persistencia em SQLite. Uma unica conexao compartilhada; todos os metodos sao
 * synchronized, entao cada operacao (verificar + gravar) e atomica entre as threads dos clientes.
 * As listas de tokens (ListasTokens) sao alteradas nos mesmos metodos, junto com o banco.
 */
public class BancoDados {

    // Protocolo 3.3: token expira apos 30 minutos sem uso
    private static final long VALIDADE_TOKEN_MS = 30 * 60 * 1000L;
    private static final ZoneId FUSO = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter FORMATO_DATA_HORA = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    // Protocolo 3.15: conta de administrador padrao, igual em todos os servidores da turma
    public static final String ADMIN_USER = "admin";
    public static final String ADMIN_EMAIL = "admin@admin.com";
    public static final String ADMIN_SENHA = "admin";

    private final SecureRandom random = new SecureRandom();
    private final Connection conexao;
    private final ListasTokens listas = new ListasTokens();

    public record Usuario(long id, String user, String email, String role, String createdAt) {
    }

    /** Conteudo bruto de uma tabela: nomes das colunas e valores de cada linha (null = NULL no banco). */
    public record Tabela(List<String> colunas, List<List<String>> linhas) {
    }

    /** Token ativo e o dono dele, como exibido na interface do servidor. */
    public record Sessao(String token, String user, String email) {
    }

    /** Sala com seus horarios de funcionamento (slots, codigo da UTFPR) na ordem da tabela de aulas. */
    public record Sala(long id, String name, int capacity, String location, List<String> resources,
                       String roomStatus, List<String> slots) {
    }

    /** Reserva como devolvida no list_reservations: "roomName" e o nome da sala e "user" e o dono. */
    public record Reserva(long id, long roomId, String roomName, String user, String date, String startTime,
                          String endTime, String topic, int participants) {
    }

    /**
     * Reserva com todos os dados (read_reservation, update_reservation e delete_reservation): "roomName" e o nome
     * da sala, "usuarioId" e "user" identificam o dono e "createdAt" e a data e hora local da criacao.
     */
    public record ReservaCompleta(long id, long roomId, String roomName, long usuarioId, String user, String date,
                                  String startTime, String endTime, String topic, int participants,
                                  String createdAt) {
    }

    /** Usuario com sessao ativa, como exibido no painel "Usuarios logados" do servidor. */
    public record Logado(String user, String email, String role, String token, String ultimoUso) {
    }

    /** Reserva de uma sala num dia, para montar a agenda do read_room; "usuarioId" identifica o dono. */
    public record ReservaDoDia(long id, long usuarioId, String user, String startTime, String endTime) {
    }

    /** Novos valores de uma sala no update_room; null significa "nao alterar". */
    public record AlteracaoSala(String name, Integer capacity, String location, List<String> resources,
                                String roomStatus, List<String> slots) {
    }

    /** Resultado do login: usuario null = credenciais incorretas; usuario com token null = sessao ativa. */
    public record Login(Usuario usuario, String token) {
    }

    /** Resultado das operacoes de administrador sobre outro usuario ou sobre uma sala. */
    public enum Resultado { OK, NAO_ENCONTRADO, ULTIMO_ADMIN, USER_EM_USO, NOME_EM_USO, RESERVAS_ATIVAS }

    // Tabelas que a interface do servidor pode exibir
    public static final List<String> TABELAS = List.of("usuarios", "tokens", "salas", "sala_slots", "reservas");

    public BancoDados(String arquivo) throws SQLException {
        conexao = DriverManager.getConnection("jdbc:sqlite:" + arquivo);
        criarTabelas();
        encerrarSessoesAnteriores();
        garantirAdminPadrao();
    }

    private void criarTabelas() throws SQLException {
        try (Statement st = conexao.createStatement()) {
            st.execute("""
                    CREATE TABLE IF NOT EXISTS usuarios (
                        id         INTEGER PRIMARY KEY AUTOINCREMENT,
                        user       TEXT NOT NULL UNIQUE,
                        email      TEXT NOT NULL UNIQUE,
                        senha_hash TEXT NOT NULL,
                        senha_salt TEXT NOT NULL,
                        role       TEXT NOT NULL,
                        created_at TEXT NOT NULL
                    )""");
            // Tokens invalidados continuam na tabela para nunca serem reutilizados (protocolo 3.4)
            st.execute("""
                    CREATE TABLE IF NOT EXISTS tokens (
                        token      TEXT PRIMARY KEY,
                        usuario_id INTEGER NOT NULL,
                        ultimo_uso INTEGER NOT NULL,
                        ativo      INTEGER NOT NULL
                    )""");
            // room_id = id; AUTOINCREMENT garante que um id removido nunca volta (room_id e imutavel)
            st.execute("""
                    CREATE TABLE IF NOT EXISTS salas (
                        id          INTEGER PRIMARY KEY AUTOINCREMENT,
                        name        TEXT NOT NULL UNIQUE,
                        capacity    INTEGER NOT NULL,
                        location    TEXT NOT NULL,
                        resources   TEXT NOT NULL,
                        room_status TEXT NOT NULL
                    )""");
            // Horarios de funcionamento no codigo da UTFPR, um por linha (ex.: "2M1")
            st.execute("""
                    CREATE TABLE IF NOT EXISTS sala_slots (
                        sala_id INTEGER NOT NULL,
                        slot    TEXT NOT NULL,
                        PRIMARY KEY (sala_id, slot)
                    )""");
            // reservation_id = id; AUTOINCREMENT garante que um id removido nunca volta (reservation_id e imutavel).
            // created_at e gravado pelo servidor no create_reservation (hora local, America/Sao_Paulo)
            st.execute("""
                    CREATE TABLE IF NOT EXISTS reservas (
                        id           INTEGER PRIMARY KEY AUTOINCREMENT,
                        sala_id      INTEGER NOT NULL,
                        usuario_id   INTEGER NOT NULL,
                        date         TEXT NOT NULL,
                        start_time   TEXT NOT NULL,
                        end_time     TEXT NOT NULL,
                        topic        TEXT NOT NULL,
                        participants INTEGER NOT NULL,
                        created_at   TEXT NOT NULL DEFAULT (strftime('%Y-%m-%d %H:%M:%S', 'now', 'localtime'))
                    )""");
        }
        migrarHorariosAntigos();
        migrarCreatedAtReservas();
    }

    /**
     * Bancos da EP-2 criaram a tabela reservas sem created_at (exigido no read_reservation). A coluna e
     * acrescentada e as reservas antigas recebem a data e hora da migracao.
     */
    private void migrarCreatedAtReservas() throws SQLException {
        try (Statement st = conexao.createStatement()) {
            ResultSet rs = st.executeQuery("PRAGMA table_info(reservas)");
            while (rs.next()) {
                if ("created_at".equals(rs.getString("name"))) {
                    return;
                }
            }
            st.execute("ALTER TABLE reservas ADD COLUMN created_at TEXT");
            try (PreparedStatement ps = conexao.prepareStatement("UPDATE reservas SET created_at = ?")) {
                ps.setString(1, LocalDateTime.now(FUSO).format(FORMATO_DATA_HORA));
                ps.executeUpdate();
            }
            System.out.println("Tabela reservas atualizada com a coluna created_at.");
        }
    }

    /**
     * Bancos da EP-2.2 guardavam os horarios como {"day": "segunda", "slot": "M1"} na tabela sala_horarios.
     * O protocolo 2.8 usa o codigo da UTFPR: cada linha vira "2M1" em sala_slots e a tabela antiga sai.
     */
    private void migrarHorariosAntigos() throws SQLException {
        try (Statement st = conexao.createStatement()) {
            if (!st.executeQuery("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'sala_horarios'").next()) {
                return;
            }
            int migrados = st.executeUpdate("""
                    INSERT OR IGNORE INTO sala_slots (sala_id, slot)
                    SELECT sala_id, CASE day WHEN 'segunda' THEN '2' WHEN 'terca' THEN '3' WHEN 'quarta' THEN '4'
                                             WHEN 'quinta' THEN '5' WHEN 'sexta' THEN '6' WHEN 'sabado' THEN '7' END || slot
                    FROM sala_horarios""");
            st.execute("DROP TABLE sala_horarios");
            System.out.println(migrados + " horario(s) de sala convertidos para o codigo da UTFPR (ex.: 2M1).");
        }
    }

    /**
     * As listas de tokens comecam vazias, e reiniciar o servidor derruba todas as conexoes,
     * o que pela decisao do projeto conta como logout: os tokens que ficaram ativos sao invalidados.
     */
    private void encerrarSessoesAnteriores() throws SQLException {
        try (Statement st = conexao.createStatement()) {
            int encerradas = st.executeUpdate("UPDATE tokens SET ativo = 0 WHERE ativo = 1");
            if (encerradas > 0) {
                System.out.println(encerradas + " sessao(oes) da execucao anterior invalidada(s).");
            }
        }
    }

    /**
     * Garante a conta de administrador padrao a cada inicializacao (decisao do projeto, mais forte que a 3.15):
     * se a conta admin@admin.com existe, volta a ter role admin (senha e user nao mudam); se nao existe,
     * ela e criada, e uma conta antiga que ocupe o user "admin" com outro email e apagada antes.
     */
    public synchronized void garantirAdminPadrao() throws SQLException {
        Long id = idPor("email", ADMIN_EMAIL);
        if (id != null) {
            if (!"admin".equals(buscarUsuario(id).role())) {
                alterarRole(id, "admin");
                System.out.println("Administrador padrao " + ADMIN_EMAIL + " voltou a ter role admin.");
            }
            return;
        }
        Long ocupante = idPor("user", ADMIN_USER);
        if (ocupante != null) {
            String email = buscarUsuario(ocupante).email();
            apagarConta(ocupante);
            System.out.println("Conta '" + ADMIN_USER + "' (email " + email
                    + ") removida para criar o administrador padrao.");
        }
        inserirUsuario(ADMIN_USER, ADMIN_EMAIL, ADMIN_SENHA, "admin");
        System.out.println("Administrador padrao criado: " + ADMIN_EMAIL + " / senha " + ADMIN_SENHA + ".");
    }

    /**
     * Cadastra um usuario comum. Retorna false se o user ou o email ja existirem,
     * seja num usuario comum, seja num administrador (todos ficam na mesma tabela).
     */
    public synchronized boolean cadastrar(String user, String email, String senha) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("SELECT 1 FROM usuarios WHERE user = ? OR email = ?")) {
            ps.setString(1, user);
            ps.setString(2, email);
            if (ps.executeQuery().next()) {
                return false;
            }
        }
        inserirUsuario(user, email, senha, "user");
        return true;
    }

    /**
     * Login inteiro numa unica secao critica (protocolo 3.11 e 3.12): confere as credenciais e, se estiverem
     * certas, verifica a sessao ativa e cria o token. Com dois logins simultaneos, um recebe o token e o outro nao.
     */
    public synchronized Login entrar(String email, String senha) throws SQLException {
        Usuario usuario = autenticar(email, senha);
        return new Login(usuario, usuario == null ? null : abrirSessao(usuario.id()));
    }

    /** Retorna o usuario se email e senha conferem; null caso contrario. */
    public synchronized Usuario autenticar(String email, String senha) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("SELECT id FROM usuarios WHERE email = ?")) {
            ps.setString(1, email);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
                return null;
            }
            long id = rs.getLong("id");
            return senhaConfere(id, senha) ? buscarUsuario(id) : null;
        }
    }

    public synchronized boolean senhaConfere(long usuarioId, String senha) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("SELECT senha_hash, senha_salt FROM usuarios WHERE id = ?")) {
            ps.setLong(1, usuarioId);
            ResultSet rs = ps.executeQuery();
            return rs.next() && MessageDigest.isEqual(
                    rs.getString("senha_hash").getBytes(StandardCharsets.UTF_8),
                    hash(rs.getString("senha_salt"), senha).getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * Abre uma sessao e devolve o novo token, que entra na lista do perfil do usuario (protocolo 3.14).
     * Retorna null se o usuario ja tiver uma sessao ativa (protocolo 3.5).
     */
    public synchronized String abrirSessao(long usuarioId) throws SQLException {
        if (possuiSessaoAtiva(usuarioId)) {
            return null;
        }
        String token;
        do {
            token = HexFormat.of().formatHex(bytesAleatorios(32));
        } while (tokenJaEmitido(token));

        try (PreparedStatement ps = conexao.prepareStatement(
                "INSERT INTO tokens (token, usuario_id, ultimo_uso, ativo) VALUES (?, ?, ?, 1)")) {
            ps.setString(1, token);
            ps.setLong(2, usuarioId);
            ps.setLong(3, System.currentTimeMillis());
            ps.executeUpdate();
        }
        listas.adicionar(token, buscarUsuario(usuarioId).role());
        return token;
    }

    /**
     * Valida o token e renova sua validade (protocolo 3.3).
     * Retorna o dono do token, ou null se o token nao estiver nas listas, estiver expirado ou invalidado.
     */
    public synchronized Usuario usuarioDoToken(String token) throws SQLException {
        Long usuarioId = usuarioDeTokenAtivo(token);
        if (usuarioId == null) {
            return null;
        }
        try (PreparedStatement ps = conexao.prepareStatement("UPDATE tokens SET ultimo_uso = ? WHERE token = ?")) {
            ps.setLong(1, System.currentTimeMillis());
            ps.setString(2, token);
            ps.executeUpdate();
        }
        return buscarUsuario(usuarioId);
    }

    /** Protocolo 3.14: so um token da whitelist de admin libera as operacoes de administrador. */
    public synchronized boolean tokenEhAdmin(String token) {
        return listas.ehAdmin(token);
    }

    /** Invalida o token. Retorna false se ele ja nao era valido. */
    public synchronized boolean invalidarToken(String token) throws SQLException {
        if (usuarioDeTokenAtivo(token) == null) {
            return false;
        }
        desativarToken(token);
        return true;
    }

    /**
     * Atualiza user e/ou senha; null significa "nao alterar".
     * Retorna false se o novo user ja pertencer a outro usuario.
     */
    public synchronized boolean atualizar(long usuarioId, String novoUser, String novaSenha) throws SQLException {
        if (novoUser != null) {
            try (PreparedStatement ps = conexao.prepareStatement("SELECT 1 FROM usuarios WHERE user = ? AND id <> ?")) {
                ps.setString(1, novoUser);
                ps.setLong(2, usuarioId);
                if (ps.executeQuery().next()) {
                    return false;
                }
            }
            try (PreparedStatement ps = conexao.prepareStatement("UPDATE usuarios SET user = ? WHERE id = ?")) {
                ps.setString(1, novoUser);
                ps.setLong(2, usuarioId);
                ps.executeUpdate();
            }
        }
        if (novaSenha != null) {
            String salt = HexFormat.of().formatHex(bytesAleatorios(16));
            try (PreparedStatement ps = conexao.prepareStatement(
                    "UPDATE usuarios SET senha_hash = ?, senha_salt = ? WHERE id = ?")) {
                ps.setString(1, hash(salt, novaSenha));
                ps.setString(2, salt);
                ps.setLong(3, usuarioId);
                ps.executeUpdate();
            }
        }
        return true;
    }

    /**
     * Remove o usuario e invalida seus tokens.
     * Retorna false se ele for o ultimo administrador.
     */
    public synchronized boolean removerUsuario(long usuarioId) throws SQLException {
        Usuario usuario = buscarUsuario(usuarioId);
        if (usuario != null && "admin".equals(usuario.role()) && contarAdmins() <= 1) {
            return false;
        }
        apagarConta(usuarioId);
        return true;
    }

    /** Todos os cadastros, em ordem de criacao (admin_list_users). */
    public synchronized List<Usuario> listarUsuarios() throws SQLException {
        List<Usuario> usuarios = new ArrayList<>();
        try (Statement st = conexao.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT id, user, email, role, created_at FROM usuarios ORDER BY id");
            while (rs.next()) {
                usuarios.add(usuario(rs));
            }
        }
        return usuarios;
    }

    /** Usuario com o user informado, ou null se nao existir. */
    public synchronized Usuario buscarPorUser(String user) throws SQLException {
        Long id = idPor("user", user);
        return id == null ? null : buscarUsuario(id);
    }

    /**
     * admin_update_user: altera user, senha e/ou role do usuario alvo; null significa "nao alterar".
     * Mudar o role move o token ativo do alvo para a outra lista na hora (protocolo 3.14).
     */
    public synchronized Resultado atualizarComoAdmin(String alvo, String novoUser, String novaSenha, String novoRole)
            throws SQLException {
        Usuario usuario = buscarPorUser(alvo);
        if (usuario == null) {
            return Resultado.NAO_ENCONTRADO;
        }
        if ("user".equals(novoRole) && "admin".equals(usuario.role()) && contarAdmins() <= 1) {
            return Resultado.ULTIMO_ADMIN;
        }
        if (!atualizar(usuario.id(), novoUser, novaSenha)) {
            return Resultado.USER_EM_USO;
        }
        if (novoRole != null && !novoRole.equals(usuario.role())) {
            alterarRole(usuario.id(), novoRole);
        }
        return Resultado.OK;
    }

    /** admin_delete_user: apaga o cadastro do alvo e encerra a sessao dele. */
    public synchronized Resultado removerComoAdmin(String alvo) throws SQLException {
        Usuario usuario = buscarPorUser(alvo);
        if (usuario == null) {
            return Resultado.NAO_ENCONTRADO;
        }
        return removerUsuario(usuario.id()) ? Resultado.OK : Resultado.ULTIMO_ADMIN;
    }

    /** Sessoes de administradores (whitelist) para a interface; tokens vencidos saem das listas antes. */
    public synchronized List<Sessao> sessoesAdmins() throws SQLException {
        return sessoes(listas.tokensAdmins());
    }

    /** Sessoes de usuarios comuns para a interface; tokens vencidos saem das listas antes. */
    public synchronized List<Sessao> sessoesUsuarios() throws SQLException {
        return sessoes(listas.tokensUsuarios());
    }

    /**
     * Chamado sempre que uma das listas de tokens muda (login, logout, queda de conexao, expiracao, remocao,
     * promocao ou rebaixamento). A interface do servidor usa para manter a lista de usuarios logados atualizada.
     */
    public void setOuvinteSessoes(Runnable ouvinte) {
        listas.setOuvinte(ouvinte);
    }

    /**
     * Usuarios com sessao ativa (as duas listas de tokens), em ordem de user, com o perfil e o ultimo uso do token.
     * Tokens vencidos saem das listas aqui (protocolo 3.3).
     */
    public synchronized List<Logado> usuariosLogados() throws SQLException {
        List<Logado> logados = new ArrayList<>();
        for (String token : listas.todos()) {
            Long usuarioId = usuarioDeTokenAtivo(token);
            Usuario usuario = usuarioId == null ? null : buscarUsuario(usuarioId);
            if (usuario == null) {
                continue;
            }
            String ultimoUso = "-";
            try (PreparedStatement ps = conexao.prepareStatement("SELECT ultimo_uso FROM tokens WHERE token = ?")) {
                ps.setString(1, token);
                ResultSet rs = ps.executeQuery();
                if (rs.next()) {
                    ultimoUso = java.time.Instant.ofEpochMilli(rs.getLong(1)).atZone(FUSO).toLocalTime()
                            .format(DateTimeFormatter.ofPattern("HH:mm:ss"));
                }
            }
            logados.add(new Logado(usuario.user(), usuario.email(), listas.ehAdmin(token) ? "admin" : "user", token,
                    ultimoUso));
        }
        logados.sort(java.util.Comparator.comparing(Logado::user));
        return logados;
    }

    /**
     * create_room: cadastra a sala com room_status "active".
     * Retorna o room_id gerado, ou null se ja existir uma sala com o mesmo nome (comparacao exata).
     */
    public synchronized Long criarSala(String name, int capacity, String location, List<String> resources,
                                       List<String> slots) throws SQLException {
        if (idSalaPorNome(name) != null) {
            return null;
        }
        long id;
        try (PreparedStatement ps = conexao.prepareStatement(
                "INSERT INTO salas (name, capacity, location, resources, room_status) VALUES (?, ?, ?, ?, 'active')",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, name);
            ps.setInt(2, capacity);
            ps.setString(3, location);
            ps.setString(4, Json.GSON.toJson(resources));
            ps.executeUpdate();
            ResultSet chave = ps.getGeneratedKeys();
            chave.next();
            id = chave.getLong(1);
        }
        gravarSlots(id, slots);
        return id;
    }

    /** list_rooms: todas as salas em ordem de room_id; minCapacity null = sem filtro. */
    public synchronized List<Sala> listarSalas(Integer minCapacity) throws SQLException {
        List<Long> ids = new ArrayList<>();
        try (PreparedStatement ps = conexao.prepareStatement("SELECT id FROM salas WHERE capacity >= ? ORDER BY id")) {
            ps.setInt(1, minCapacity == null ? 0 : minCapacity);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                ids.add(rs.getLong("id"));
            }
        }
        List<Sala> salas = new ArrayList<>();
        for (long id : ids) {
            salas.add(buscarSala(id));
        }
        return salas;
    }

    /** Sala com o room_id informado, ou null se nao existir. */
    public synchronized Sala buscarSala(long id) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("SELECT * FROM salas WHERE id = ?")) {
            ps.setLong(1, id);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
                return null;
            }
            List<String> resources = List.of(Json.GSON.fromJson(rs.getString("resources"), String[].class));
            return new Sala(id, rs.getString("name"), rs.getInt("capacity"), rs.getString("location"),
                    resources, rs.getString("room_status"), slots(id));
        }
    }

    /**
     * Disponibilidade no list_rooms: false se a sala estiver inactive, se alguma aula do periodo nao estiver nos
     * slots da sala naquele dia da semana (regra 8.4, domingo nunca) ou se houver reserva que conflite com o periodo.
     * Ha conflito quando novo_inicio < fim_existente e novo_fim > inicio_existente; encostar nao conflita (regra 5.4).
     * HH:MM com dois digitos permite comparar os horarios como texto.
     */
    public synchronized boolean disponivel(Sala sala, LocalDate data, String startTime, String endTime)
            throws SQLException {
        if (!"active".equals(sala.roomStatus())
                || !Horarios.dentroDoFuncionamento(sala.slots(), data, startTime, endTime)) {
            return false;
        }
        return !conflito(sala.id(), data.toString(), startTime, endTime, null);
    }

    /**
     * Ha outra reserva da sala na data que se sobrepoe ao periodo (regra 5.4: novo_inicio < fim_existente e
     * novo_fim > inicio_existente; encostar nao e conflito). ignorarId: a propria reserva, no update_reservation.
     * HH:MM com dois digitos permite comparar os horarios como texto.
     */
    public synchronized boolean conflito(long salaId, String date, String startTime, String endTime, Long ignorarId)
            throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("""
                SELECT 1 FROM reservas WHERE sala_id = ? AND date = ? AND start_time < ? AND end_time > ?
                AND (? IS NULL OR id <> ?)""")) {
            ps.setLong(1, salaId);
            ps.setString(2, date);
            ps.setString(3, endTime);
            ps.setString(4, startTime);
            ps.setObject(5, ignorarId);
            ps.setObject(6, ignorarId);
            return ps.executeQuery().next();
        }
    }

    /**
     * create_reservation: grava a reserva com created_at na hora local do servidor e devolve o reservation_id.
     * As checagens (sala, capacidade, funcionamento, conflito) sao feitas antes, sob o lock da sala (LocksSalas).
     */
    public synchronized long criarReserva(long salaId, long usuarioId, String date, String startTime, String endTime,
                                          String topic, int participants) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("""
                INSERT INTO reservas (sala_id, usuario_id, date, start_time, end_time, topic, participants, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)""", Statement.RETURN_GENERATED_KEYS)) {
            ps.setLong(1, salaId);
            ps.setLong(2, usuarioId);
            ps.setString(3, date);
            ps.setString(4, startTime);
            ps.setString(5, endTime);
            ps.setString(6, topic);
            ps.setInt(7, participants);
            ps.setString(8, LocalDateTime.now(FUSO).format(FORMATO_DATA_HORA));
            ps.executeUpdate();
            ResultSet chave = ps.getGeneratedKeys();
            chave.next();
            return chave.getLong(1);
        }
    }

    /** Reserva com o reservation_id informado, com o nome da sala e o user do dono; null se nao existir. */
    public synchronized ReservaCompleta buscarReserva(long id) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("""
                SELECT r.id, r.sala_id, s.name, r.usuario_id, u.user, r.date, r.start_time, r.end_time, r.topic,
                       r.participants, r.created_at
                FROM reservas r JOIN salas s ON s.id = r.sala_id JOIN usuarios u ON u.id = r.usuario_id
                WHERE r.id = ?""")) {
            ps.setLong(1, id);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
                return null;
            }
            return new ReservaCompleta(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getLong(4), rs.getString(5),
                    rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getInt(10),
                    rs.getString(11));
        }
    }

    /** update_reservation: grava os valores finais (novos ou atuais) de horario, assunto e participantes. */
    /**
     * update_reservation (v2.10): grava sala, dia, horario, assunto e participantes resultantes. Trocar a sala ou o
     * dia libera o horario antigo no mesmo UPDATE (regra 5.6).
     */
    public synchronized void atualizarReserva(long id, long salaId, String date, String startTime, String endTime,
                                              String topic, int participants) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("UPDATE reservas SET sala_id = ?, date = ?, "
                + "start_time = ?, end_time = ?, topic = ?, participants = ? WHERE id = ?")) {
            ps.setLong(1, salaId);
            ps.setString(2, date);
            ps.setString(3, startTime);
            ps.setString(4, endTime);
            ps.setString(5, topic);
            ps.setInt(6, participants);
            ps.setLong(7, id);
            ps.executeUpdate();
        }
    }

    /** delete_reservation: apaga a reserva e libera a sala na hora. */
    public synchronized void apagarReserva(long id) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("DELETE FROM reservas WHERE id = ?")) {
            ps.setLong(1, id);
            ps.executeUpdate();
        }
    }

    /** Regra 9.1: reserva ativa e a que ainda nao terminou (date + end_time no futuro, hora do servidor). */
    public static boolean reservaAtiva(String date, String endTime) {
        return (date + " " + endTime).compareTo(agora()) > 0;
    }

    /** Data e hora atuais do servidor (America/Sao_Paulo), usadas na regra do passado (9.3). */
    public static LocalDateTime agoraServidor() {
        return LocalDateTime.now(FUSO);
    }

    /** Reservas da sala na data, em ordem de horario, para a agenda do read_room (protocolo 8.5). */
    public synchronized List<ReservaDoDia> reservasDoDia(long salaId, String date) throws SQLException {
        List<ReservaDoDia> reservas = new ArrayList<>();
        try (PreparedStatement ps = conexao.prepareStatement("""
                SELECT r.id, r.usuario_id, u.user, r.start_time, r.end_time
                FROM reservas r JOIN usuarios u ON u.id = r.usuario_id
                WHERE r.sala_id = ? AND r.date = ? ORDER BY r.start_time, r.id""")) {
            ps.setLong(1, salaId);
            ps.setString(2, date);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                reservas.add(new ReservaDoDia(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)));
            }
        }
        return reservas;
    }

    /**
     * update_room: aplica so os campos nao nulos. resources null mantem a lista e a lista vazia apaga todos
     * (["0"] na requisicao, regra 9.7); slots null mantem os horarios (regra 8.7), e mudar o funcionamento nao apaga
     * reservas. Nome de outra sala → NOME_EM_USO; capacidade menor que os participants de uma reserva ativa →
     * RESERVAS_ATIVAS (respondido como 409 "Capacidade menor que participantes de reservas ativas", regra 9.6).
     */
    public synchronized Resultado atualizarSala(long id, AlteracaoSala alteracao) throws SQLException {
        if (buscarSala(id) == null) {
            return Resultado.NAO_ENCONTRADO;
        }
        if (alteracao.name() != null) {
            Long outra = idSalaPorNome(alteracao.name());
            if (outra != null && outra != id) {
                return Resultado.NOME_EM_USO;
            }
        }
        if (alteracao.capacity() != null) {
            try (PreparedStatement ps = conexao.prepareStatement(
                    "SELECT 1 FROM reservas WHERE sala_id = ? AND participants > ? AND date || ' ' || end_time > ?")) {
                ps.setLong(1, id);
                ps.setInt(2, alteracao.capacity());
                ps.setString(3, agora());
                if (ps.executeQuery().next()) {
                    return Resultado.RESERVAS_ATIVAS;
                }
            }
        }
        atualizarColuna(id, "name", alteracao.name());
        atualizarColuna(id, "capacity", alteracao.capacity());
        atualizarColuna(id, "location", alteracao.location());
        atualizarColuna(id, "resources", alteracao.resources() == null ? null : Json.GSON.toJson(alteracao.resources()));
        atualizarColuna(id, "room_status", alteracao.roomStatus());
        if (alteracao.slots() != null) {
            gravarSlots(id, alteracao.slots());
        }
        return Resultado.OK;
    }

    /**
     * delete_room: recusa (RESERVAS_ATIVAS) se houver reserva que ainda nao terminou;
     * senao apaga a sala, os horarios e as reservas passadas dela.
     */
    public synchronized Resultado removerSala(long id) throws SQLException {
        if (buscarSala(id) == null) {
            return Resultado.NAO_ENCONTRADO;
        }
        try (PreparedStatement ps = conexao.prepareStatement(
                "SELECT 1 FROM reservas WHERE sala_id = ? AND date || ' ' || end_time > ?")) {
            ps.setLong(1, id);
            ps.setString(2, agora());
            if (ps.executeQuery().next()) {
                return Resultado.RESERVAS_ATIVAS;
            }
        }
        for (String sql : List.of("DELETE FROM reservas WHERE sala_id = ?", "DELETE FROM sala_slots WHERE sala_id = ?",
                "DELETE FROM salas WHERE id = ?")) {
            try (PreparedStatement ps = conexao.prepareStatement(sql)) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
        }
        return Resultado.OK;
    }

    /**
     * list_reservations: reservas em ordem de data e horario.
     * usuarioId null = todas (scope "all"); date e roomId null = sem filtro.
     */
    public synchronized List<Reserva> listarReservas(Long usuarioId, String date, Long roomId) throws SQLException {
        String sql = """
                SELECT r.id, r.sala_id, s.name, u.user, r.date, r.start_time, r.end_time, r.topic, r.participants
                FROM reservas r JOIN salas s ON s.id = r.sala_id JOIN usuarios u ON u.id = r.usuario_id
                WHERE (? IS NULL OR r.usuario_id = ?) AND (? IS NULL OR r.date = ?) AND (? IS NULL OR r.sala_id = ?)
                ORDER BY r.date, r.start_time, r.id""";
        List<Reserva> reservas = new ArrayList<>();
        try (PreparedStatement ps = conexao.prepareStatement(sql)) {
            ps.setObject(1, usuarioId);
            ps.setObject(2, usuarioId);
            ps.setObject(3, date);
            ps.setObject(4, date);
            ps.setObject(5, roomId);
            ps.setObject(6, roomId);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                reservas.add(new Reserva(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getInt(9)));
            }
        }
        return reservas;
    }

    /** Le a tabela usuarios inteira (usada pela interface e pelos testes). */
    public Tabela lerTabelaUsuarios() throws SQLException {
        return lerTabela("usuarios");
    }

    /** Le uma das TABELAS inteira, com todas as colunas, exatamente como esta gravada (usada pela interface). */
    public synchronized Tabela lerTabela(String nome) throws SQLException {
        if (!TABELAS.contains(nome)) {
            throw new IllegalArgumentException("Tabela desconhecida: " + nome);
        }
        try (Statement st = conexao.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT * FROM " + nome + " ORDER BY rowid");
            ResultSetMetaData meta = rs.getMetaData();
            List<String> colunas = new ArrayList<>();
            for (int i = 1; i <= meta.getColumnCount(); i++) {
                colunas.add(meta.getColumnName(i));
            }
            List<List<String>> linhas = new ArrayList<>();
            while (rs.next()) {
                List<String> linha = new ArrayList<>();
                for (int i = 1; i <= colunas.size(); i++) {
                    linha.add(rs.getString(i));
                }
                linhas.add(linha);
            }
            return new Tabela(colunas, linhas);
        }
    }

    private List<Sessao> sessoes(List<String> tokens) throws SQLException {
        List<Sessao> sessoes = new ArrayList<>();
        for (String token : tokens) {
            Long usuarioId = usuarioDeTokenAtivo(token);
            Usuario usuario = usuarioId == null ? null : buscarUsuario(usuarioId);
            if (usuario != null) {
                sessoes.add(new Sessao(token, usuario.user(), usuario.email()));
            }
        }
        return sessoes;
    }

    private Long idSalaPorNome(String name) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("SELECT id FROM salas WHERE name = ?")) {
            ps.setString(1, name);
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getLong("id") : null;
        }
    }

    /** Slots da sala na ordem da tabela de aulas (dia e depois aula). */
    private List<String> slots(long salaId) throws SQLException {
        List<String> slots = new ArrayList<>();
        try (PreparedStatement ps = conexao.prepareStatement("SELECT slot FROM sala_slots WHERE sala_id = ?")) {
            ps.setLong(1, salaId);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                slots.add(rs.getString("slot"));
            }
        }
        slots.sort(Horarios.ORDEM);
        return slots;
    }

    /** Substitui os horarios da sala pela lista informada. */
    private void gravarSlots(long salaId, List<String> slots) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("DELETE FROM sala_slots WHERE sala_id = ?")) {
            ps.setLong(1, salaId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conexao.prepareStatement("INSERT INTO sala_slots (sala_id, slot) VALUES (?, ?)")) {
            for (String slot : slots) {
                ps.setLong(1, salaId);
                ps.setString(2, slot);
                ps.executeUpdate();
            }
        }
    }

    /** Atualiza uma coluna da sala; valor null significa "nao alterar". */
    private void atualizarColuna(long salaId, String coluna, Object valor) throws SQLException {
        if (valor == null) {
            return;
        }
        try (PreparedStatement ps = conexao.prepareStatement("UPDATE salas SET " + coluna + " = ? WHERE id = ?")) {
            ps.setObject(1, valor);
            ps.setLong(2, salaId);
            ps.executeUpdate();
        }
    }

    /** Data e hora local do servidor no formato "AAAA-MM-DD HH:MM", comparavel com date || ' ' || end_time. */
    private static String agora() {
        return LocalDateTime.now(FUSO).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }

    private void inserirUsuario(String user, String email, String senha, String role) throws SQLException {
        String salt = HexFormat.of().formatHex(bytesAleatorios(16));
        try (PreparedStatement ps = conexao.prepareStatement(
                "INSERT INTO usuarios (user, email, senha_hash, senha_salt, role, created_at) VALUES (?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, user);
            ps.setString(2, email);
            ps.setString(3, hash(salt, senha));
            ps.setString(4, salt);
            ps.setString(5, role);
            ps.setString(6, LocalDateTime.now(FUSO).format(FORMATO_DATA_HORA));
            ps.executeUpdate();
        }
    }

    /** Grava o novo role e move os tokens ativos do usuario para a lista correspondente. */
    private void alterarRole(long usuarioId, String role) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("UPDATE usuarios SET role = ? WHERE id = ?")) {
            ps.setString(1, role);
            ps.setLong(2, usuarioId);
            ps.executeUpdate();
        }
        for (String token : tokensAtivos(usuarioId)) {
            listas.mover(token, role);
        }
    }

    /** Apaga o cadastro, todas as reservas (protocolo 3.13) e invalida os tokens do usuario, no banco e nas listas. */
    private void apagarConta(long usuarioId) throws SQLException {
        for (String token : tokensAtivos(usuarioId)) {
            listas.remover(token);
        }
        try (PreparedStatement ps = conexao.prepareStatement("DELETE FROM reservas WHERE usuario_id = ?")) {
            ps.setLong(1, usuarioId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conexao.prepareStatement("UPDATE tokens SET ativo = 0 WHERE usuario_id = ?")) {
            ps.setLong(1, usuarioId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = conexao.prepareStatement("DELETE FROM usuarios WHERE id = ?")) {
            ps.setLong(1, usuarioId);
            ps.executeUpdate();
        }
    }

    private Usuario buscarUsuario(long id) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement(
                "SELECT id, user, email, role, created_at FROM usuarios WHERE id = ?")) {
            ps.setLong(1, id);
            ResultSet rs = ps.executeQuery();
            return rs.next() ? usuario(rs) : null;
        }
    }

    private static Usuario usuario(ResultSet rs) throws SQLException {
        return new Usuario(rs.getLong("id"), rs.getString("user"), rs.getString("email"),
                rs.getString("role"), rs.getString("created_at"));
    }

    /** Id do usuario cujo campo ("user" ou "email") tem o valor informado, ou null. */
    private Long idPor(String campo, String valor) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("SELECT id FROM usuarios WHERE " + campo + " = ?")) {
            ps.setString(1, valor);
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getLong("id") : null;
        }
    }

    /**
     * Dono do token se ele estiver nas listas e dentro da validade; tokens vencidos sao desativados aqui.
     * As listas sao a fonte da sessao ativa; o banco guarda o ultimo uso e o historico de tokens.
     */
    private Long usuarioDeTokenAtivo(String token) throws SQLException {
        if (!listas.ativo(token)) {
            return null;
        }
        long usuarioId;
        long ultimoUso;
        try (PreparedStatement ps = conexao.prepareStatement(
                "SELECT usuario_id, ultimo_uso FROM tokens WHERE token = ? AND ativo = 1")) {
            ps.setString(1, token);
            ResultSet rs = ps.executeQuery();
            if (!rs.next()) {
                listas.remover(token);
                return null;
            }
            usuarioId = rs.getLong("usuario_id");
            ultimoUso = rs.getLong("ultimo_uso");
        }
        if (System.currentTimeMillis() - ultimoUso > VALIDADE_TOKEN_MS) {
            desativarToken(token);
            return null;
        }
        return usuarioId;
    }

    private List<String> tokensAtivos(long usuarioId) throws SQLException {
        List<String> tokens = new ArrayList<>();
        try (PreparedStatement ps = conexao.prepareStatement(
                "SELECT token FROM tokens WHERE usuario_id = ? AND ativo = 1")) {
            ps.setLong(1, usuarioId);
            ResultSet rs = ps.executeQuery();
            while (rs.next()) {
                tokens.add(rs.getString("token"));
            }
        }
        return tokens;
    }

    private boolean possuiSessaoAtiva(long usuarioId) throws SQLException {
        for (String token : tokensAtivos(usuarioId)) {
            if (usuarioDeTokenAtivo(token) != null) {
                return true;
            }
        }
        return false;
    }

    private boolean tokenJaEmitido(String token) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("SELECT 1 FROM tokens WHERE token = ?")) {
            ps.setString(1, token);
            return ps.executeQuery().next();
        }
    }

    private void desativarToken(String token) throws SQLException {
        try (PreparedStatement ps = conexao.prepareStatement("UPDATE tokens SET ativo = 0 WHERE token = ?")) {
            ps.setString(1, token);
            ps.executeUpdate();
        }
        listas.remover(token);
    }

    private int contarAdmins() throws SQLException {
        try (Statement st = conexao.createStatement()) {
            ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM usuarios WHERE role = 'admin'");
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private byte[] bytesAleatorios(int quantidade) {
        byte[] bytes = new byte[quantidade];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String hash(String salt, String senha) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update(salt.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(sha.digest(senha.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
