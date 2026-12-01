package br.edu.utfpr.sd.cliente;

import br.edu.utfpr.sd.comum.ConexaoJson;
import br.edu.utfpr.sd.comum.Horarios;
import br.edu.utfpr.sd.comum.Json;
import br.edu.utfpr.sd.comum.ValidacaoCadastro;
import br.edu.utfpr.sd.comum.ValidacaoSala;
import br.edu.utfpr.sd.gui.PainelJson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/**
 * Interface grafica do cliente. Conecta em qualquer servidor da turma (IP e porta informados)
 * e envia as mensagens do CRUD do proprio cadastro, exibindo todos os JSONs trocados.
 * O login e o mesmo para todos; o role devolvido decide a interface: usuario comum ve "Minha conta",
 * administrador ve tambem a aba "Administracao" (operacoes admin_*). O role so monta a tela (protocolo 3.14):
 * quem libera as operacoes e o servidor. A aba "Reservas" vale para qualquer usuario logado: disponibilidade,
 * criar, ler, alterar e cancelar as proprias reservas.
 */
public class ClienteApp extends Application {

    private static final String SEM_CONEXAO = "Desconectado";
    private static final String NAO_ALTERAR = "(nao alterar)";
    // Primeiro item das listas de horario do filtro: nenhum horario escolhido, a chave nao e enviada
    private static final String SEM_FILTRO = "";
    // Hora do servidor no protocolo (regra 9.1): America/Sao_Paulo
    private static final ZoneId FUSO_SERVIDOR = ZoneId.of("America/Sao_Paulo");
    private static final String RESPOSTA_GRANDE =
            "Resposta do servidor excede " + ConexaoJson.TAMANHO_MAXIMO + " bytes e foi descartada.";

    // Conexao e sessao; so sao acessadas pela thread de rede
    private ConexaoJson conexao;
    // IP e porta digitados no momento da operacao
    private volatile String[] enderecoAtual;
    private final ExecutorService rede = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Rede-Cliente");
        t.setDaemon(true);
        return t;
    });

    // Protocolo 3.2: o cliente guarda o token em memoria durante a sessao (acessado na thread da interface)
    private String token;
    private String role;
    // Servidor que emitiu o token; conectar em outro servidor descarta a sessao
    private String servidorDoToken;
    // User lido no ultimo read_user; indica quando uma operacao de admin atinge a propria conta
    private String meuUsuario;

    private final BooleanProperty ocupado = new SimpleBooleanProperty(false);
    // Requisicoes enviadas e ainda sem resposta (thread da interface). Uma operacao pode disparar recargas
    // automaticas logo em seguida; o cliente so fica livre quando todas terminam
    private int pendentes;
    private final BooleanProperty conectado = new SimpleBooleanProperty(false);
    private final BooleanProperty logado = new SimpleBooleanProperty(false);

    private final PainelJson painelJson = new PainelJson("Mensagens JSON enviadas e recebidas");

    // Barra de conexao
    private final TextField campoIp = new TextField("127.0.0.1");
    private final TextField campoPorta = new TextField();
    private final Label indicadorConexao = new Label(SEM_CONEXAO);
    private final Label indicadorSessao = new Label("Sem sessao");

    // Aba Login
    private final TabPane abas = new TabPane();
    private Tab abaLogin;
    private Tab abaConta;
    private final TextField loginEmail = new TextField();
    private final PasswordField loginSenha = new PasswordField();
    private final TextField cadastroEmail = new TextField();
    private final TextField cadastroUsuario = new TextField();
    private final PasswordField cadastroSenha = new PasswordField();
    private final Label retornoLogin = retorno();

    // Aba Minha conta
    private final Label lidoUsuario = valorLido();
    private final Label lidoEmail = valorLido();
    private final Label lidoPerfil = valorLido();
    private final Label lidoCriadoEm = valorLido();
    private final TextField novoUsuario = new TextField();
    private final PasswordField novaSenha = new PasswordField();
    private final PasswordField senhaExclusao = new PasswordField();
    private final Label retornoConta = retorno();

    // Aba Administracao (so existe no TabPane quando a sessao e de admin)
    private Tab abaAdmin;
    private final TableView<JsonObject> tabelaUsuarios = new TableView<>();
    private final Label contagemUsuarios = new Label("Ainda nao listado.");
    private final TextField alvo = new TextField();
    private final Label adminLidoUsuario = valorLido();
    private final Label adminLidoEmail = valorLido();
    private final Label adminLidoPerfil = valorLido();
    private final Label adminLidoCriadoEm = valorLido();
    private final TextField adminNovoUsuario = new TextField();
    private final PasswordField adminNovaSenha = new PasswordField();
    private final ComboBox<String> adminNovoPerfil =
            new ComboBox<>(FXCollections.observableArrayList(NAO_ALTERAR, "user", "admin"));
    private final Label retornoAdmin = retorno();

    // Aba Salas (so existe no TabPane quando a sessao e de admin)
    private Tab abaSalas;
    private final TableView<JsonObject> tabelaSalas = new TableView<>();
    private final Label contagemSalas = new Label("Ainda nao listado.");
    private final TextField filtroData = new TextField();
    // Protocolo 8.3: start_time e o inicio de uma aula e end_time o fim de uma aula da UTFPR
    private final ComboBox<String> filtroInicio = listaHorarios(Horarios.INICIOS);
    private final ComboBox<String> filtroFim = listaHorarios(Horarios.FINS);
    private final TextField filtroCapacidade = new TextField();
    private final TextField salaAlvo = new TextField();
    private final Label salaLidaId = valorLido();
    private final Label salaLidaNome = valorLido();
    private final Label salaLidaCapacidade = valorLido();
    private final Label salaLidaLocal = valorLido();
    private final Label salaLidaRecursos = valorLido();
    private final Label salaLidaStatus = valorLido();
    private final Label salaLidaHorarios = valorLido();
    private final TextField leituraData = new TextField();
    private final TableView<JsonObject> tabelaAgenda = new TableView<>();
    private final Label contagemAgenda = new Label("Informe uma data para ver a agenda do dia.");
    private final TextField novaSalaNome = new TextField();
    private final TextField novaSalaCapacidade = new TextField();
    private final TextField novaSalaLocal = new TextField();
    private final TextField novaSalaRecursos = new TextField();
    private final GradeHorarios novaSalaHorarios = new GradeHorarios();
    private final TextField editSalaNome = new TextField();
    private final TextField editSalaCapacidade = new TextField();
    private final TextField editSalaLocal = new TextField();
    private final TextField editSalaRecursos = new TextField();
    // Regra 9.7 (v2.9): resources [] mantem a lista e ["0"] apaga todos os recursos
    private final CheckBox editSalaApagarRecursos = new CheckBox("Apagar todos os recursos (envia resources [\"0\"])");
    private final ComboBox<String> editSalaStatus =
            new ComboBox<>(FXCollections.observableArrayList(NAO_ALTERAR, "active", "inactive"));
    private final CheckBox editSalaEnviarHorarios = new CheckBox("Substituir os horarios (envia slots)");
    private final GradeHorarios editSalaHorarios = new GradeHorarios();
    private final TextField agendaData = new TextField();
    private final TableView<JsonObject> tabelaReservas = new TableView<>();
    private final Label contagemReservas = new Label("Ainda nao listado.");
    private final Label retornoSalas = retorno();

    // Aba Reservas (qualquer usuario logado)
    private Tab abaReservas;
    private final TableView<JsonObject> resTabelaSalas = new TableView<>();
    private final Label resContagemSalas = new Label("Ainda nao listado.");
    private final TextField resFiltroData = new TextField();
    private final ComboBox<String> resFiltroInicio = listaHorarios(Horarios.INICIOS);
    private final ComboBox<String> resFiltroFim = listaHorarios(Horarios.FINS);
    private final TextField resFiltroCapacidade = new TextField();
    private final TextField resSala = new TextField();
    private final TextField resData = new TextField();
    private final ComboBox<String> resInicio = listaHorarios(Horarios.INICIOS);
    private final ComboBox<String> resFim = listaHorarios(Horarios.FINS);
    private final TableView<JsonObject> resTabelaAgenda = new TableView<>();
    // A tabela de horarios mostra uma sala (read_room com room_id) ou todas (sem room_id, v2.11)
    private boolean agendaDeTodas;
    private final Label resContagemAgenda = new Label("Escolha a sala e a data e clique em Ver horarios do dia.");
    private final Label resDisponivel = valorLido();
    private final TextField resTopico = new TextField();
    private final TextField resParticipantes = new TextField();
    private final TableView<JsonObject> resTabelaMinhas = new TableView<>();
    private final Label resContagemMinhas = new Label("Ainda nao listado.");
    private final TextField resMinhasData = new TextField();
    private final TextField resMinhasSala = new TextField();
    private final TextField resReservaId = new TextField();
    private final Label resLidaId = valorLido();
    private final Label resLidaSala = valorLido();
    private final Label resLidaUsuario = valorLido();
    private final Label resLidaData = valorLido();
    private final Label resLidaHorario = valorLido();
    private final Label resLidaTopico = valorLido();
    private final Label resLidaParticipantes = valorLido();
    private final Label resLidaCriadaEm = valorLido();
    // update_reservation: "" (primeiro item / campo em branco) = nao alterar
    private final ComboBox<String> resNovoInicio = listaHorarios(Horarios.INICIOS);
    private final ComboBox<String> resNovoFim = listaHorarios(Horarios.FINS);
    private final TextField resNovoTopico = new TextField();
    private final TextField resNovosParticipantes = new TextField();
    // v2.10: troca de sala e de dia no update_reservation; em branco = chave nao enviada (nao alterar)
    private final TextField resNovaSala = new TextField();
    private final TextField resNovaData = new TextField();
    private final Label retornoReservas = retorno();

    private final TextField campoJsonManual = new TextField();

    @Override
    public void start(Stage palco) {
        abaLogin = new Tab("Login", rolavel(conteudoLogin()));
        abaConta = new Tab("Minha conta", comRetornoFixo(retornoConta, conteudoConta()));
        abaAdmin = new Tab("Administracao", comRetornoFixo(retornoAdmin, conteudoAdmin()));
        abaSalas = new Tab("Salas", comRetornoFixo(retornoSalas, conteudoSalas()));
        abaReservas = new Tab("Reservas", comRetornoFixo(retornoReservas, conteudoReservas()));
        abas.getTabs().addAll(abaLogin, abaConta, abaReservas);
        abas.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        abaConta.disableProperty().bind(logado.not());
        abaReservas.disableProperty().bind(logado.not());

        SplitPane centro = new SplitPane(abas, areaJson());
        centro.setDividerPositions(0.42);
        centro.setPadding(new Insets(8));

        BorderPane raiz = new BorderPane();
        raiz.setTop(barraConexao());
        raiz.setCenter(centro);

        Scene cena = new Scene(raiz, 1200, 760);
        cena.getStylesheets().add(PainelJson.class.getResource("estilo.css").toExternalForm());
        palco.setTitle("Cliente - Agendamento de Salas");
        palco.setScene(cena);
        palco.setMinWidth(900);
        palco.setMinHeight(560);
        palco.show();
        campoPorta.requestFocus();
    }

    @Override
    public void stop() {
        rede.submit(this::desconectar);
        rede.shutdown();
    }

    // ------------------------------------------------------------------ layout

    private HBox barraConexao() {
        campoIp.setPromptText("IP do servidor");
        campoIp.setPrefColumnCount(12);
        campoPorta.setPromptText("Porta");
        campoPorta.setPrefColumnCount(6);
        campoIp.disableProperty().bind(conectado);
        campoPorta.disableProperty().bind(conectado);

        Button conectar = new Button("Conectar");
        conectar.getStyleClass().add("botao-principal");
        conectar.disableProperty().bind(conectado.or(ocupado));
        conectar.setOnAction(e -> conectar());
        campoPorta.setOnAction(e -> conectar());

        Button desconectar = new Button("Desconectar");
        desconectar.disableProperty().bind(conectado.not().or(ocupado));
        desconectar.setOnAction(e -> executar(() -> {
            desconectar();
            return null;
        }, r -> painelJson.evento("", "Conexao encerrada pelo cliente.")));

        indicadorConexao.getStyleClass().add("indicador");
        indicadorSessao.getStyleClass().add("indicador");

        Region espaco = new Region();
        HBox.setHgrow(espaco, Priority.ALWAYS);
        HBox barra = new HBox(new Label("IP:"), campoIp, new Label("Porta:"), campoPorta, conectar, desconectar,
                espaco, indicadorConexao, indicadorSessao);
        barra.getStyleClass().add("barra-topo");
        return barra;
    }

    private VBox conteudoLogin() {
        GridPane formLogin = formulario(
                "Email", loginEmail,
                "Senha", loginSenha);
        loginEmail.setPromptText("joao.silva@email.com");
        loginSenha.setOnAction(e -> login());
        Button entrar = botao("Entrar (login)", this::login);
        entrar.getStyleClass().add("botao-principal");
        VBox cartaoLogin = cartao("Entrar", "O servidor identifica o usuario pelo email e senha e devolve um token.",
                formLogin, entrar);

        GridPane formCadastro = formulario(
                "Email", cadastroEmail,
                "Usuario", cadastroUsuario,
                "Senha", cadastroSenha);
        cadastroEmail.setPromptText("joao.silva@email.com");
        cadastroUsuario.setPromptText("joao");
        Label dica = new Label("Usuario: apenas letras minusculas (a-z), 1 a 30.  "
                + "Senha: letras e numeros, 1 a 20.  O cadastro nasce com perfil \"user\" e nao faz login.");
        dica.getStyleClass().add("dica");
        dica.setWrapText(true);
        VBox cartaoCadastro = cartao("Cadastrar novo usuario", "Envia a mensagem register.",
                formCadastro, dica, botao("Cadastrar (register)", this::register));

        VBox conteudo = new VBox(12, cartaoLogin, retornoLogin, cartaoCadastro);
        conteudo.setPadding(new Insets(12));
        return conteudo;
    }

    private VBox conteudoConta() {
        GridPane dados = new GridPane();
        dados.setHgap(12);
        dados.setVgap(6);
        String[] rotulos = {"Usuario", "Email", "Perfil", "Criado em"};
        Label[] valores = {lidoUsuario, lidoEmail, lidoPerfil, lidoCriadoEm};
        for (int i = 0; i < rotulos.length; i++) {
            dados.addRow(i, new Label(rotulos[i] + ":"), valores[i]);
        }
        VBox cartaoLeitura = cartao("Meus dados", "Envia read_user: le o proprio cadastro a partir do token.",
                botao("Pesquisar meus dados (read_user)", this::readUser), dados);

        GridPane formUpdate = formulario(
                "Novo usuario", novoUsuario,
                "Nova senha", novaSenha);
        novoUsuario.setPromptText("em branco = nao alterar");
        novaSenha.setPromptText("em branco = nao alterar");
        Label dicaUpdate = new Label("Campos em branco sao enviados como \"\" e nao sao alterados. "
                + "O email nao pode ser alterado (a chave nao e enviada).");
        dicaUpdate.getStyleClass().add("dica");
        dicaUpdate.setWrapText(true);
        VBox cartaoUpdate = cartao("Atualizar dados", "Envia update_user.",
                formUpdate, dicaUpdate, botao("Atualizar (update_user)", this::updateUser));

        GridPane formDelete = formulario("Senha", senhaExclusao);
        Button excluir = botao("Excluir meu cadastro (delete_user)", this::deleteUser);
        excluir.getStyleClass().add("botao-perigo");
        VBox cartaoDelete = cartao("Excluir cadastro", "Envia delete_user. A senha confirma a operacao.",
                formDelete, excluir);

        VBox cartaoLogout = cartao("Sessao", "Envia logout: o servidor invalida o token.",
                botao("Sair (logout)", this::logout));

        VBox conteudo = new VBox(12, cartaoLeitura, cartaoUpdate, cartaoDelete, cartaoLogout);
        conteudo.setPadding(new Insets(12));
        return conteudo;
    }

    private VBox conteudoAdmin() {
        tabelaUsuarios.setPlaceholder(new Label("Clique em Listar para pedir os usuarios ao servidor."));
        tabelaUsuarios.getColumns().add(colunaJson("user", 120));
        tabelaUsuarios.getColumns().add(colunaJson("email", 220));
        tabelaUsuarios.getColumns().add(colunaJson("role", 70));
        tabelaUsuarios.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        tabelaUsuarios.setPrefHeight(220);
        // Clicar numa linha escolhe o usuario alvo das operacoes abaixo
        tabelaUsuarios.getSelectionModel().selectedItemProperty().addListener((obs, antes, item) -> {
            if (item != null) {
                alvo.setText(texto(item, "user"));
            }
        });
        contagemUsuarios.getStyleClass().add("contador");
        VBox cartaoLista = cartao("Usuarios cadastrados",
                "Envia admin_list_users: lista todos os usuarios. Clique numa linha para escolher o usuario alvo.",
                botao("Listar usuarios (admin_list_users)", this::adminListUsers), contagemUsuarios, tabelaUsuarios);

        alvo.setPromptText("joao");
        VBox cartaoAlvo = cartao("Usuario alvo",
                "Enviado como target_user nas operacoes abaixo. Quem faz a operacao e identificado pelo token.",
                formulario("Usuario alvo", alvo));

        GridPane dados = new GridPane();
        dados.setHgap(12);
        dados.setVgap(6);
        String[] rotulos = {"Usuario", "Email", "Perfil", "Criado em"};
        Label[] valores = {adminLidoUsuario, adminLidoEmail, adminLidoPerfil, adminLidoCriadoEm};
        for (int i = 0; i < rotulos.length; i++) {
            dados.addRow(i, new Label(rotulos[i] + ":"), valores[i]);
        }
        VBox cartaoLeitura = cartao("Ler usuario", "Envia admin_read_user: le o cadastro do usuario alvo.",
                botao("Ler usuario alvo (admin_read_user)", this::adminReadUser), dados);

        adminNovoUsuario.setPromptText("em branco = nao alterar");
        adminNovaSenha.setPromptText("em branco = nao alterar");
        adminNovoPerfil.getSelectionModel().select(NAO_ALTERAR);
        adminNovoPerfil.setMaxWidth(Double.MAX_VALUE);
        GridPane formUpdate = formulario(
                "Novo usuario", adminNovoUsuario,
                "Nova senha", adminNovaSenha,
                "Perfil", adminNovoPerfil);
        Label dicaUpdate = new Label("Campos em branco e \"" + NAO_ALTERAR + "\" sao enviados como \"\" e nao sao alterados. "
                + "O email nao pode ser alterado (a chave nao e enviada). Mudar o perfil vale na hora, sem novo login.");
        dicaUpdate.getStyleClass().add("dica");
        dicaUpdate.setWrapText(true);
        VBox cartaoUpdate = cartao("Atualizar usuario", "Envia admin_update_user: altera user, senha e/ou perfil do alvo.",
                formUpdate, dicaUpdate, botao("Atualizar usuario alvo (admin_update_user)", this::adminUpdateUser));

        Button excluir = botao("Excluir usuario alvo (admin_delete_user)", this::adminDeleteUser);
        excluir.getStyleClass().add("botao-perigo");
        VBox cartaoDelete = cartao("Excluir usuario",
                "Envia admin_delete_user: apaga o cadastro do alvo e encerra a sessao dele.", excluir);

        VBox conteudo = new VBox(12, cartaoLista, cartaoAlvo, cartaoLeitura, cartaoUpdate, cartaoDelete);
        conteudo.setPadding(new Insets(12));
        return conteudo;
    }

    private VBox conteudoSalas() {
        // Listagem (list_rooms) com os filtros opcionais do protocolo
        tabelaSalas.setPlaceholder(new Label("Clique em Listar para pedir as salas ao servidor."));
        tabelaSalas.getColumns().add(colunaJson("room_id", 60));
        tabelaSalas.getColumns().add(colunaJson("name", 130));
        tabelaSalas.getColumns().add(colunaJson("capacity", 70));
        tabelaSalas.getColumns().add(colunaJson("location", 130));
        tabelaSalas.getColumns().add(coluna("resources", 120, s -> String.join(", ", recursos(s))));
        tabelaSalas.getColumns().add(coluna("room_status", 130, s -> statusLegivel(texto(s, "room_status"))));
        tabelaSalas.getColumns().add(colunaJson("available", 70));
        tabelaSalas.getColumns().add(coluna("slots", 260, s -> Horarios.resumo(GradeHorarios.lerSlots(s))));
        tabelaSalas.setPrefHeight(220);
        tabelaSalas.getSelectionModel().selectedItemProperty().addListener((obs, antes, sala) -> {
            if (sala != null) {
                salaAlvo.setText(texto(sala, "room_id"));
            }
        });
        filtroData.setPromptText("AAAA-MM-DD");
        filtroCapacidade.setPromptText("ex.: 6");
        GridPane filtros = formulario(
                "Data", filtroData,
                "Inicio", filtroInicio,
                "Fim", filtroFim,
                "Cap. minima", filtroCapacidade);
        Label dicaFiltros = new Label("Filtros opcionais (em branco = nao enviados). Data, inicio e fim vao juntos; "
                + "com eles cada sala vem com \"available\". Inicio e fim sao os horarios das aulas da UTFPR "
                + "(ex.: 13:00 a 14:40 = T1 e T2); a sala so fica disponivel se funcionar em todas as aulas do periodo.");
        dicaFiltros.getStyleClass().add("dica");
        dicaFiltros.setWrapText(true);
        contagemSalas.getStyleClass().add("contador");
        VBox cartaoLista = cartao("Salas cadastradas",
                "Envia list_rooms. Clique numa linha para escolher a sala alvo.",
                filtros, dicaFiltros, botao("Listar salas (list_rooms)", this::listRooms), contagemSalas, tabelaSalas);

        salaAlvo.setPromptText("room_id, ex.: 1");
        VBox cartaoAlvo = cartao("Sala alvo", "Enviada como room_id nas operacoes de ler, atualizar, excluir e agenda.",
                formulario("room_id", salaAlvo));

        GridPane dados = new GridPane();
        dados.setHgap(12);
        dados.setVgap(6);
        String[] rotulos = {"room_id", "Nome", "Capacidade", "Localizacao", "Recursos", "Status", "Horarios"};
        Label[] valores = {salaLidaId, salaLidaNome, salaLidaCapacidade, salaLidaLocal, salaLidaRecursos,
                salaLidaStatus, salaLidaHorarios};
        for (int i = 0; i < rotulos.length; i++) {
            valores[i].setWrapText(true);
            dados.addRow(i, new Label(rotulos[i] + ":"), valores[i]);
        }
        tabelaAgenda.setPlaceholder(new Label("Sem agenda: informe a data antes de ler a sala."));
        tabelaAgenda.getColumns().add(colunaJson("slot", 60));
        tabelaAgenda.getColumns().add(colunaJson("start_time", 80));
        tabelaAgenda.getColumns().add(colunaJson("end_time", 80));
        tabelaAgenda.getColumns().add(colunaJson("slot_status", 100));
        tabelaAgenda.getColumns().add(colunaJson("user", 100));
        tabelaAgenda.getColumns().add(colunaJson("reservation_id", 100));
        tabelaAgenda.setPrefHeight(180);
        leituraData.setPromptText("AAAA-MM-DD (opcional: traz a agenda do dia)");
        contagemAgenda.getStyleClass().add("contador");
        VBox cartaoLeitura = cartao("Ler sala",
                "Envia read_room. Com a data, o servidor devolve a agenda do dia: cada horario da sala como livre ou "
                        + "indisponivel e quem reservou. Os dados lidos tambem preenchem o formulario de atualizacao.",
                formulario("Data", leituraData), botao("Ler sala alvo (read_room)", this::readRoom), dados,
                contagemAgenda, tabelaAgenda);

        novaSalaNome.setPromptText("Sala de Estudo B12");
        novaSalaCapacidade.setPromptText("12");
        novaSalaLocal.setPromptText("Bloco B - 1 andar");
        novaSalaRecursos.setPromptText("projetor, tv  (separados por virgula; pode ficar vazio)");
        GridPane formCriar = formulario(
                "Nome", novaSalaNome,
                "Capacidade", novaSalaCapacidade,
                "Localizacao", novaSalaLocal,
                "Recursos", novaSalaRecursos);
        Label dicaCriar = new Label("Marque na grade da UTFPR (dias x aulas) os horarios em que a sala funciona, "
                + "pelo menos um (campo slots, ex.: segunda + M1 = 2M1). A sala nasce \"active\" (livre).");
        dicaCriar.getStyleClass().add("dica");
        dicaCriar.setWrapText(true);
        VBox cartaoCriar = cartao("Cadastrar sala", "Envia create_room. O servidor gera o room_id.",
                formCriar, dicaCriar, novaSalaHorarios, botao("Cadastrar sala (create_room)", this::createRoom));

        editSalaNome.setPromptText("em branco = nao alterar");
        editSalaCapacidade.setPromptText("em branco = nao alterar");
        editSalaLocal.setPromptText("em branco = nao alterar");
        editSalaRecursos.setPromptText("lista completa, separada por virgula (em branco = nao alterar)");
        editSalaRecursos.disableProperty().bind(editSalaApagarRecursos.selectedProperty());
        editSalaStatus.getSelectionModel().select(NAO_ALTERAR);
        editSalaStatus.setMaxWidth(Double.MAX_VALUE);
        GridPane formAtualizar = formulario(
                "Nome", editSalaNome,
                "Capacidade", editSalaCapacidade,
                "Localizacao", editSalaLocal,
                "Recursos", editSalaRecursos,
                "Status", editSalaStatus);
        Label dicaAtualizar = new Label("Campos em branco e \"" + NAO_ALTERAR + "\" vao como \"\" e nao sao alterados. "
                + "Status: active = livre, inactive = indisponivel. Recursos: a lista digitada substitui a lista "
                + "inteira; em branco vai como [] e mantem os atuais; para tirar todos, marque \"Apagar todos os "
                + "recursos\" (envia [\"0\"]). "
                + "Horarios: com a caixa marcada, a grade substitui todos os horarios da sala (reservas ja feitas "
                + "continuam); desmarcada, os horarios atuais sao mantidos. Use \"Ler sala\" antes para trazer os "
                + "valores atuais.");
        dicaAtualizar.getStyleClass().add("dica");
        dicaAtualizar.setWrapText(true);
        editSalaHorarios.disableProperty().bind(editSalaEnviarHorarios.selectedProperty().not());
        VBox cartaoAtualizar = cartao("Atualizar sala", "Envia update_room para a sala alvo.",
                formAtualizar, editSalaApagarRecursos, dicaAtualizar, editSalaEnviarHorarios, editSalaHorarios,
                botao("Atualizar sala alvo (update_room)", this::updateRoom));

        Button excluir = botao("Excluir sala alvo (delete_room)", this::deleteRoom);
        excluir.getStyleClass().add("botao-perigo");
        VBox cartaoExcluir = cartao("Excluir sala",
                "Envia delete_room. Sala com reservas que ainda nao terminaram nao pode ser removida.", excluir);

        tabelaReservas.setPlaceholder(new Label("Nenhuma reserva listada."));
        for (String campo : new String[] {"reservation_id", "name", "user", "date", "start_time", "end_time", "topic",
                "participants"}) {
            tabelaReservas.getColumns().add(colunaJson(campo, 90));
        }
        tabelaReservas.setPrefHeight(180);
        agendaData.setPromptText("AAAA-MM-DD (opcional)");
        contagemReservas.getStyleClass().add("contador");
        VBox cartaoAgenda = cartao("Agenda (quem reservou)",
                "Envia list_reservations com scope \"all\" e a sala alvo (em branco = todas as salas).",
                formulario("Data", agendaData), botao("Listar reservas (list_reservations)", this::listReservations),
                contagemReservas, tabelaReservas);

        VBox conteudo = new VBox(12, cartaoLista, cartaoAlvo, cartaoLeitura, cartaoCriar,
                cartaoAtualizar, cartaoExcluir, cartaoAgenda);
        conteudo.setPadding(new Insets(12));
        return conteudo;
    }

    /**
     * Aba Reservas (versao final, itens b a f): o usuario escolhe a sala, ve os horarios vagos do dia, confere a
     * disponibilidade de um periodo, reserva, consulta as proprias reservas (lista e por ID), altera e cancela.
     */
    private VBox conteudoReservas() {
        // 1. Salas: list_rooms, liberado para qualquer usuario logado
        resTabelaSalas.setPlaceholder(new Label("Clique em Listar salas para pedir as salas ao servidor."));
        resTabelaSalas.getColumns().add(colunaJson("room_id", 60));
        resTabelaSalas.getColumns().add(colunaJson("name", 130));
        resTabelaSalas.getColumns().add(colunaJson("capacity", 70));
        resTabelaSalas.getColumns().add(colunaJson("location", 120));
        resTabelaSalas.getColumns().add(coluna("room_status", 120, s -> statusLegivel(texto(s, "room_status"))));
        resTabelaSalas.getColumns().add(colunaJson("available", 70));
        resTabelaSalas.getColumns().add(coluna("slots", 240, s -> Horarios.resumo(GradeHorarios.lerSlots(s))));
        resTabelaSalas.setPrefHeight(180);
        resTabelaSalas.getSelectionModel().selectedItemProperty().addListener((obs, antes, sala) -> {
            if (sala != null) {
                resSala.setText(texto(sala, "room_id"));
            }
        });
        resFiltroData.setPromptText("AAAA-MM-DD");
        resFiltroCapacidade.setPromptText("ex.: 6");
        GridPane filtros = formulario(
                "Data", resFiltroData,
                "Inicio", resFiltroInicio,
                "Fim", resFiltroFim,
                "Cap. minima", resFiltroCapacidade);
        Label dicaFiltros = new Label("Filtros opcionais (em branco = nao enviados). Com data, inicio e fim, cada sala "
                + "vem com \"available\" (livre no periodo). Clique numa linha para escolher a sala.");
        dicaFiltros.getStyleClass().add("dica");
        dicaFiltros.setWrapText(true);
        resContagemSalas.getStyleClass().add("contador");
        VBox cartaoSalas = cartao("Salas", "Envia list_rooms.", filtros, dicaFiltros,
                botao("Listar salas (list_rooms)", this::resListRooms), resContagemSalas, resTabelaSalas);

        // 2. Sala, dia e horario escolhidos: base da disponibilidade e da nova reserva
        resSala.setPromptText("room_id, ex.: 1");
        resData.setPromptText("AAAA-MM-DD");
        GridPane escolha = formulario(
                "Sala (room_id)", resSala,
                "Data", resData,
                "Inicio", resInicio,
                "Fim", resFim);
        resTabelaAgenda.setPlaceholder(new Label("Sem agenda carregada."));
        resTabelaAgenda.getColumns().add(colunaJson("room_id", 60));
        resTabelaAgenda.getColumns().add(colunaJson("name", 110));
        resTabelaAgenda.getColumns().add(colunaJson("slot", 60));
        resTabelaAgenda.getColumns().add(colunaJson("start_time", 80));
        resTabelaAgenda.getColumns().add(colunaJson("end_time", 80));
        resTabelaAgenda.getColumns().add(colunaJson("slot_status", 100));
        resTabelaAgenda.getColumns().add(colunaJson("user", 100));
        resTabelaAgenda.getColumns().add(colunaJson("reservation_id", 100));
        resTabelaAgenda.setPrefHeight(170);
        // Clicar num horario preenche a sala, o inicio e o fim com a aula escolhida
        resTabelaAgenda.getSelectionModel().selectedItemProperty().addListener((obs, antes, item) -> {
            if (item != null && Horarios.INICIOS.contains(texto(item, "start_time"))) {
                resSala.setText(texto(item, "room_id"));
                resInicio.getSelectionModel().select(texto(item, "start_time"));
                resFim.getSelectionModel().select(texto(item, "end_time"));
            }
        });
        resContagemAgenda.getStyleClass().add("contador");
        resContagemAgenda.setWrapText(true);
        GridPane disponibilidade = new GridPane();
        disponibilidade.setHgap(12);
        disponibilidade.addRow(0, new Label("Disponivel no periodo:"), resDisponivel);
        Label dicaDisponibilidade = new Label("\"Ver horarios do dia\" envia read_room com a sala e a data: cada aula "
                + "em que a sala funciona nesse dia aparece como livre ou indisponivel (e quem reservou). \"Ver o dia "
                + "de todas as salas\" envia read_room so com a data e mostra a agenda de todas. Clique num horario "
                + "para usar a sala, o inicio e o fim. \"Verificar periodo\" envia check_availability: e so "
                + "informativo, nao reserva nada. Inicio e fim sao comeco e termino de aulas da UTFPR (13:00 a 14:40 "
                + "= T1 e T2).");
        dicaDisponibilidade.getStyleClass().add("dica");
        dicaDisponibilidade.setWrapText(true);
        // FlowPane: os tres botoes quebram linha em janelas estreitas em vez de ficarem cortados
        FlowPane botoesDisponibilidade = new FlowPane(8, 8,
                botao("Ver horarios do dia (read_room)", this::resVerAgenda),
                botao("Ver o dia de todas as salas (read_room sem room_id)", this::resVerDiaTodas),
                botao("Verificar periodo (check_availability)", this::checkAvailability));
        VBox cartaoDisponibilidade = cartao("Disponibilidade da sala",
                "Sala, dia e horarios vagos.", escolha, dicaDisponibilidade, botoesDisponibilidade, disponibilidade,
                resContagemAgenda, resTabelaAgenda);

        // 3. Nova reserva: usa a sala, a data e o periodo escolhidos acima
        resTopico.setPromptText("Reuniao de projeto");
        resParticipantes.setPromptText("6");
        Label dicaNova = new Label("Usa a sala, a data, o inicio e o fim escolhidos em \"Disponibilidade da sala\". "
                + "Topico: ate 60 letras, numeros, espacos, ',', '.' ou '-', sem acentos. Participantes: ate a "
                + "capacidade da sala.");
        dicaNova.getStyleClass().add("dica");
        dicaNova.setWrapText(true);
        Button reservar = botao("Reservar (create_reservation)", this::createReservation);
        reservar.getStyleClass().add("botao-principal");
        VBox cartaoNova = cartao("Nova reserva", "Envia create_reservation. O servidor devolve o reservation_id.",
                formulario("Topico", resTopico, "Participantes", resParticipantes), dicaNova, reservar);

        // 4. Minhas reservas: list_reservations (scope mine) e leitura por ID
        resTabelaMinhas.setPlaceholder(new Label("Nenhuma reserva listada."));
        for (String campo : new String[] {"reservation_id", "room_id", "name", "date", "start_time", "end_time",
                "topic", "participants"}) {
            resTabelaMinhas.getColumns().add(colunaJson(campo, 90));
        }
        resTabelaMinhas.setPrefHeight(180);
        resTabelaMinhas.getSelectionModel().selectedItemProperty().addListener((obs, antes, item) -> {
            if (item != null) {
                resReservaId.setText(texto(item, "reservation_id"));
            }
        });
        resMinhasData.setPromptText("AAAA-MM-DD (opcional)");
        resMinhasSala.setPromptText("room_id (opcional)");
        resContagemMinhas.getStyleClass().add("contador");
        VBox cartaoMinhas = cartao("Minhas reservas",
                "Envia list_reservations com scope \"mine\": salas, dias e horarios reservados por voce. "
                        + "Clique numa linha para escolher a reserva alvo.",
                formulario("Data", resMinhasData, "Sala", resMinhasSala),
                botao("Listar minhas reservas (list_reservations)", this::resListReservations), resContagemMinhas,
                resTabelaMinhas);

        resReservaId.setPromptText("reservation_id, ex.: 27");
        GridPane dados = new GridPane();
        dados.setHgap(12);
        dados.setVgap(6);
        String[] rotulos = {"reservation_id", "Sala", "Usuario", "Data", "Horario", "Topico", "Participantes",
                "Criada em"};
        Label[] valores = {resLidaId, resLidaSala, resLidaUsuario, resLidaData, resLidaHorario, resLidaTopico,
                resLidaParticipantes, resLidaCriadaEm};
        for (int i = 0; i < rotulos.length; i++) {
            dados.addRow(i, new Label(rotulos[i] + ":"), valores[i]);
        }
        VBox cartaoLer = cartao("Reserva alvo (por ID)",
                "Enviada como reservation_id. \"Ler\" envia read_reservation.",
                formulario("reservation_id", resReservaId),
                botao("Ler reserva (read_reservation)", this::readReservation), dados);

        // 5. Atualizar reserva
        resNovoTopico.setPromptText("em branco = nao alterar");
        resNovosParticipantes.setPromptText("em branco = nao alterar");
        resNovaSala.setPromptText("room_id; em branco = nao alterar");
        resNovaData.setPromptText("AAAA-MM-DD; em branco = nao alterar");
        GridPane formAtualizar = formulario(
                "Nova sala", resNovaSala,
                "Novo dia", resNovaData,
                "Novo inicio", resNovoInicio,
                "Novo fim", resNovoFim,
                "Novo topico", resNovoTopico,
                "Participantes", resNovosParticipantes);
        Label dicaAtualizar = new Label("Preencha so o que vai mudar (pelo menos um campo). Inicio, fim, topico e "
                + "participantes em branco vao como \"\"; sala e dia em branco nao sao enviados. Trocar a sala ou o "
                + "dia confere a sala nova (capacidade, funcionamento e horario livre) e libera o horario antigo. "
                + "Para liberar a sala antes, encurte o fim da reserva. So o dono altera a reserva.");
        dicaAtualizar.getStyleClass().add("dica");
        dicaAtualizar.setWrapText(true);
        VBox cartaoAtualizar = cartao("Atualizar reserva", "Envia update_reservation para a reserva alvo.",
                formAtualizar, dicaAtualizar,
                botao("Atualizar reserva alvo (update_reservation)", this::updateReservation));

        // 6. Cancelar / liberar a sala
        Button cancelar = botao("Cancelar reserva / liberar sala (delete_reservation)", this::deleteReservation);
        cancelar.getStyleClass().add("botao-perigo");
        VBox cartaoCancelar = cartao("Cancelar reserva",
                "Envia delete_reservation: cancela a reserva alvo e libera a sala na hora. So reservas ativas "
                        + "(que ainda nao terminaram).", cancelar);

        VBox conteudo = new VBox(12, cartaoSalas, cartaoDisponibilidade, cartaoNova, cartaoMinhas, cartaoLer,
                cartaoAtualizar, cartaoCancelar);
        conteudo.setPadding(new Insets(12));
        return conteudo;
    }

    private VBox areaJson() {
        VBox.setVgrow(painelJson, Priority.ALWAYS);
        campoJsonManual.setPromptText("{\"op\": \"...\"}  - enviado exatamente como digitado");
        campoJsonManual.setOnAction(e -> jsonManual());
        HBox.setHgrow(campoJsonManual, Priority.ALWAYS);
        Button enviar = botao("Enviar JSON manual", this::jsonManual);
        HBox manual = new HBox(8, campoJsonManual, enviar);
        manual.setAlignment(Pos.CENTER_LEFT);
        VBox area = new VBox(8, painelJson, manual);
        return area;
    }

    // ------------------------------------------------------------------ operacoes

    private void register() {
        // Regra 2.12 (v2.9): o servidor recusa maiusculas em user e email; o cliente pode converter antes de enviar
        String email = cadastroEmail.getText().toLowerCase(Locale.ROOT);
        String user = cadastroUsuario.getText().toLowerCase(Locale.ROOT);
        String password = cadastroSenha.getText();
        if (!dadosValidos(retornoLogin, ValidacaoCadastro.email(email), ValidacaoCadastro.user(user),
                ValidacaoCadastro.password(password))) {
            return;
        }

        JsonObject req = requisicao("register");
        req.addProperty("email", email);
        req.addProperty("user", user);
        req.addProperty("password", password);
        enviar(req, retornoLogin, resp -> {
            if (sucesso(resp)) {
                // O cadastro nao cria sessao: aproveita o email para o login
                loginEmail.setText(email);
                cadastroEmail.clear();
                cadastroUsuario.clear();
                cadastroSenha.clear();
                loginSenha.requestFocus();
            }
        });
    }

    private void login() {
        JsonObject req = requisicao("login");
        // Regra 2.12: email so em minusculas; o cliente converte antes de enviar, como no cadastro
        req.addProperty("email", loginEmail.getText().toLowerCase(Locale.ROOT));
        req.addProperty("password", loginSenha.getText());
        String servidor = enderecoInformado();
        enviar(req, retornoLogin, resp -> {
            if (sucesso(resp)) {
                token = texto(resp, "token");
                role = texto(resp, "role");
                servidorDoToken = servidor;
                meuUsuario = null;
                loginSenha.clear();
                limparDadosLidos();
                limparDadosAdmin();
                atualizarSessao();
                // Administrador vai para a interface de administracao; usuario comum, para a propria conta
                boolean admin = ehAdmin();
                abas.getSelectionModel().select(admin ? abaAdmin : abaConta);
                mostrar(admin ? retornoAdmin : retornoConta, "info", "Login realizado como " + loginEmail.getText()
                        + (role.isEmpty() ? "" : " (perfil " + role + ")") + ".");
            }
        });
    }

    private void readUser() {
        enviar(requisicaoComToken("read_user"), retornoConta, resp -> {
            if (sucesso(resp)) {
                meuUsuario = texto(resp, "user");
                lidoUsuario.setText(meuUsuario);
                lidoEmail.setText(texto(resp, "email"));
                lidoPerfil.setText(texto(resp, "role"));
                lidoCriadoEm.setText(texto(resp, "created_at"));
                // Um admin pode ter promovido ou rebaixado esta conta durante a sessao: a tela acompanha
                String perfilAtual = texto(resp, "role");
                if (!perfilAtual.isEmpty() && !perfilAtual.equals(role)) {
                    role = perfilAtual;
                    atualizarSessao();
                    mostrar(retornoConta, "info", "Seu perfil agora e " + role + "; a interface foi ajustada.");
                }
            }
        });
    }

    private void updateUser() {
        String user = novoUsuario.getText().toLowerCase(Locale.ROOT);
        String password = novaSenha.getText();
        // Campo vazio significa "nao alterar", entao so os preenchidos sao conferidos
        if (!dadosValidos(retornoConta, user.isEmpty() ? null : ValidacaoCadastro.user(user),
                password.isEmpty() ? null : ValidacaoCadastro.password(password))) {
            return;
        }

        JsonObject req = requisicaoComToken("update_user");
        req.addProperty("user", user);
        req.addProperty("password", password);
        enviar(req, retornoConta, resp -> {
            if (sucesso(resp)) {
                if (!user.isEmpty()) {
                    lidoUsuario.setText(user);
                }
                novoUsuario.clear();
                novaSenha.clear();
            }
        });
    }

    private void deleteUser() {
        Alert confirmacao = new Alert(Alert.AlertType.CONFIRMATION,
                "O cadastro sera removido do servidor e a sessao encerrada.", ButtonType.OK, ButtonType.CANCEL);
        confirmacao.setHeaderText("Excluir o proprio cadastro?");
        if (confirmacao.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            return;
        }
        JsonObject req = requisicaoComToken("delete_user");
        req.addProperty("password", senhaExclusao.getText());
        enviar(req, retornoConta, resp -> {
            if (sucesso(resp)) {
                senhaExclusao.clear();
                encerrarSessao("Cadastro removido. Faca um novo cadastro ou entre com outra conta.");
            }
        });
    }

    private void logout() {
        enviar(requisicaoComToken("logout"), retornoConta, resp -> {
            if (sucesso(resp)) {
                encerrarSessao("Logout realizado. Token descartado.");
            }
        });
    }

    private void adminListUsers() {
        adminListUsers(false);
    }

    /** @param recarga listagem automatica depois de outra operacao: so mostra mensagem se der erro */
    private void adminListUsers(boolean recarga) {
        enviar(requisicaoComToken("admin_list_users"), retornoAdmin, recarga, resp -> {
            if (sucesso(resp)) {
                List<JsonObject> usuarios = new ArrayList<>();
                JsonElement lista = resp.get("users");
                if (lista != null && lista.isJsonArray()) {
                    for (JsonElement item : lista.getAsJsonArray()) {
                        if (item.isJsonObject()) {
                            usuarios.add(item.getAsJsonObject());
                        }
                    }
                }
                tabelaUsuarios.setItems(FXCollections.observableArrayList(usuarios));
                contagemUsuarios.setText("count: " + texto(resp, "count") + " usuario(s)");
            }
        });
    }

    private void adminReadUser() {
        String usuarioAlvo = alvoValido();
        if (usuarioAlvo == null) {
            return;
        }
        JsonObject req = requisicaoComToken("admin_read_user");
        req.addProperty("target_user", usuarioAlvo);
        enviar(req, retornoAdmin, resp -> {
            limparLeituraAdmin();
            if (sucesso(resp)) {
                adminLidoUsuario.setText(texto(resp, "user"));
                adminLidoEmail.setText(texto(resp, "email"));
                adminLidoPerfil.setText(texto(resp, "role"));
                adminLidoCriadoEm.setText(texto(resp, "created_at"));
            }
            recarregarSeNaoEncontrado(resp);
        });
    }

    private void adminUpdateUser() {
        String usuarioAlvo = alvoValido();
        if (usuarioAlvo == null) {
            return;
        }
        String user = adminNovoUsuario.getText().toLowerCase(Locale.ROOT);
        String password = adminNovaSenha.getText();
        String perfil = adminNovoPerfil.getValue();
        String novoRole = perfil == null || NAO_ALTERAR.equals(perfil) ? "" : perfil;
        // Campo vazio significa "nao alterar", entao so os preenchidos sao conferidos
        if (!dadosValidos(retornoAdmin, user.isEmpty() ? null : ValidacaoCadastro.user(user),
                password.isEmpty() ? null : ValidacaoCadastro.password(password))) {
            return;
        }

        JsonObject req = requisicaoComToken("admin_update_user");
        req.addProperty("target_user", usuarioAlvo);
        req.addProperty("user", user);
        req.addProperty("password", password);
        req.addProperty("role", novoRole);
        enviar(req, retornoAdmin, resp -> {
            if (sucesso(resp)) {
                adminNovoUsuario.clear();
                adminNovaSenha.clear();
                adminNovoPerfil.getSelectionModel().select(NAO_ALTERAR);
                if (!user.isEmpty()) {
                    alvo.setText(user);
                }
                limparLeituraAdmin();
                // O admin alterou a propria conta: rebaixar-se tira a aba de administracao
                if (usuarioAlvo.equals(meuUsuario)) {
                    if (!user.isEmpty()) {
                        meuUsuario = user;
                    }
                    if (!novoRole.isEmpty() && !novoRole.equals(role)) {
                        role = novoRole;
                        atualizarSessao();
                    }
                }
                if (ehAdmin()) {
                    adminListUsers(true);
                }
            }
            recarregarSeNaoEncontrado(resp);
        });
    }

    private void adminDeleteUser() {
        String usuarioAlvo = alvoValido();
        if (usuarioAlvo == null) {
            return;
        }
        Alert confirmacao = new Alert(Alert.AlertType.CONFIRMATION,
                "O cadastro de '" + usuarioAlvo + "' sera removido do servidor e a sessao dele encerrada.",
                ButtonType.OK, ButtonType.CANCEL);
        confirmacao.setHeaderText("Excluir o usuario " + usuarioAlvo + "?");
        if (confirmacao.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            return;
        }
        JsonObject req = requisicaoComToken("admin_delete_user");
        req.addProperty("target_user", usuarioAlvo);
        enviar(req, retornoAdmin, resp -> {
            if (sucesso(resp)) {
                if (usuarioAlvo.equals(meuUsuario)) {
                    encerrarSessao("Sua propria conta foi removida. Faca um novo cadastro ou entre com outra conta.");
                    return;
                }
                alvo.clear();
                limparLeituraAdmin();
                adminListUsers(true);
            }
            recarregarSeNaoEncontrado(resp);
        });
    }

    private void listRooms() {
        listRooms(false);
    }

    /**
     * @param recarga listagem automatica depois de outra operacao: so mostra mensagem se der erro, para nao
     *                esconder o retorno da operacao (ex.: "201 - Sala cadastrada com sucesso"); com filtros
     *                invalidos, a recarga nao e enviada
     */
    private void listRooms(boolean recarga) {
        JsonObject req = requisicaoListRooms(retornoSalas, recarga, filtroData, filtroInicio, filtroFim,
                filtroCapacidade);
        if (req == null) {
            return;
        }
        enviar(req, retornoSalas, recarga, resp -> {
            if (sucesso(resp)) {
                tabelaSalas.setItems(FXCollections.observableArrayList(objetos(resp, "rooms")));
                contagemSalas.setText("count: " + texto(resp, "count") + " sala(s)");
            }
        });
    }

    /**
     * Monta o list_rooms com os filtros opcionais preenchidos (protocolo 2.14: filtro em branco nao e enviado).
     * Devolve null se algum filtro estiver invalido; na recarga automatica nao mostra o aviso.
     */
    private JsonObject requisicaoListRooms(Label retorno, boolean recarga, TextField campoData,
                                           ComboBox<String> campoInicio, ComboBox<String> campoFim,
                                           TextField campoCapacidade) {
        String date = campoData.getText().trim();
        String inicio = valorOuVazio(campoInicio);
        String fim = valorOuVazio(campoFim);
        String minCapacity = campoCapacidade.getText().trim();
        int trio = (date.isEmpty() ? 0 : 1) + (inicio.isEmpty() ? 0 : 1) + (fim.isEmpty() ? 0 : 1);
        String[] problemas = {
                trio == 1 || trio == 2 ? "Informe data, inicio e fim juntos, ou deixe os tres em branco." : null,
                date.isEmpty() ? null : ValidacaoSala.date(date),
                trio == 3 ? ValidacaoSala.periodo(inicio, fim) : null,
                minCapacity.isEmpty() ? null : ValidacaoSala.minCapacity(minCapacity)};
        if (recarga ? Arrays.stream(problemas).anyMatch(Objects::nonNull) : !dadosValidos(retorno, problemas)) {
            return null;
        }
        JsonObject req = requisicaoComToken("list_rooms");
        adicionarSePreenchido(req, "date", date);
        adicionarSePreenchido(req, "start_time", inicio);
        adicionarSePreenchido(req, "end_time", fim);
        adicionarSePreenchido(req, "min_capacity", minCapacity);
        return req;
    }

    // ------------------------------------------------------------------ reservas

    private void resListRooms() {
        JsonObject req = requisicaoListRooms(retornoReservas, false, resFiltroData, resFiltroInicio, resFiltroFim,
                resFiltroCapacidade);
        if (req == null) {
            return;
        }
        enviar(req, retornoReservas, resp -> {
            if (sucesso(resp)) {
                resTabelaSalas.setItems(FXCollections.observableArrayList(objetos(resp, "rooms")));
                resContagemSalas.setText("count: " + texto(resp, "count") + " sala(s)");
            }
        });
    }

    /** read_room com a data escolhida: horarios da sala nesse dia, livres ou indisponiveis (protocolo 8.5). */
    private void resVerAgenda() {
        resVerAgenda(false);
    }

    private void resVerAgenda(boolean recarga) {
        // Recarga depois de reservar/alterar/cancelar: repete a ultima visao (uma sala ou todas)
        if (recarga && agendaDeTodas) {
            resVerDiaTodas(true);
            return;
        }
        String roomId = resSala.getText().trim();
        String date = resData.getText().trim();
        String[] problemas = {ValidacaoSala.roomId(roomId), ValidacaoSala.date(date)};
        if (recarga ? Arrays.stream(problemas).anyMatch(Objects::nonNull) : !dadosValidos(retornoReservas, problemas)) {
            return;
        }
        JsonObject req = requisicaoComToken("read_room");
        req.addProperty("room_id", roomId);
        req.addProperty("date", date);
        enviar(req, retornoReservas, recarga, resp -> {
            resTabelaAgenda.getItems().clear();
            agendaDeTodas = false;
            if (!sucesso(resp)) {
                resContagemAgenda.setText("Agenda nao carregada.");
                return;
            }
            if (!resp.has("agenda")) {
                resContagemAgenda.setText("O servidor nao devolveu a agenda.");
                return;
            }
            List<JsonObject> agenda = agendaVisivel(resp, date);
            resTabelaAgenda.setItems(FXCollections.observableArrayList(agenda));
            List<String> vagos = agenda.stream().filter(h -> "livre".equals(texto(h, "slot_status")))
                    .map(h -> texto(h, "slot") + " (" + texto(h, "start_time") + "-" + texto(h, "end_time") + ")")
                    .toList();
            resContagemAgenda.setText("Sala " + texto(resp, "name") + " em " + date + ": "
                    + objetos(resp, "agenda").size() + " horario(s) de funcionamento nesse dia"
                    + ("inactive".equals(texto(resp, "room_status")) ? " (sala inactive: indisponivel)" : "")
                    + ". Vagos: " + (vagos.isEmpty() ? "nenhum" : String.join(", ", vagos)) + "."
                    + avisoHoje(date));
        });
    }

    /**
     * read_room sem room_id e com a data (regra 9.16, v2.11): o dia inteiro de todas as salas numa requisicao.
     * Cada linha da tabela e um horario de uma sala; clicar escolhe a sala, o inicio e o fim.
     */
    private void resVerDiaTodas() {
        resVerDiaTodas(false);
    }

    private void resVerDiaTodas(boolean recarga) {
        String date = resData.getText().trim();
        String problema = ValidacaoSala.date(date);
        if (recarga ? problema != null : !dadosValidos(retornoReservas, problema)) {
            return;
        }
        JsonObject req = requisicaoComToken("read_room");
        req.addProperty("date", date);
        enviar(req, retornoReservas, recarga, resp -> {
            resTabelaAgenda.getItems().clear();
            agendaDeTodas = true;
            if (!sucesso(resp)) {
                resContagemAgenda.setText("Agenda nao carregada.");
                return;
            }
            if (!resp.has("rooms")) {
                // Servidor ainda na v2.10 ou anterior: sem room_id ele responde 400 (ja mostrado acima)
                resContagemAgenda.setText("O servidor nao devolveu a lista de salas (protocolo anterior a 2.11).");
                return;
            }
            List<JsonObject> linhas = new ArrayList<>();
            List<String> resumo = new ArrayList<>();
            for (JsonObject sala : objetos(resp, "rooms")) {
                List<JsonObject> agenda = agendaVisivel(sala, date);
                linhas.addAll(agenda);
                long vagos = agenda.stream().filter(h -> "livre".equals(texto(h, "slot_status"))).count();
                resumo.add(texto(sala, "name") + " (" + texto(sala, "room_id") + "): "
                        + (objetos(sala, "agenda").isEmpty() ? "nao funciona nesse dia" : vagos + " vago(s)"));
            }
            resTabelaAgenda.setItems(FXCollections.observableArrayList(linhas));
            resContagemAgenda.setText("Todas as salas em " + date + " (count " + texto(resp, "count") + "). "
                    + (resumo.isEmpty() ? "Nenhuma sala cadastrada." : String.join("; ", resumo) + ".")
                    + avisoHoje(date));
        });
    }

    /**
     * Itens da agenda da sala prontos para a tabela, com room_id e nome da sala em cada linha. Regra 9.15: a
     * agenda nao olha a hora, entao nos horarios de hoje o cliente esconde as aulas livres que ja comecaram
     * (o create_reservation recusaria com 400).
     */
    private static List<JsonObject> agendaVisivel(JsonObject sala, String date) {
        LocalDateTime agora = LocalDateTime.now(FUSO_SERVIDOR);
        boolean hoje = date.equals(agora.toLocalDate().toString());
        List<JsonObject> linhas = new ArrayList<>();
        for (JsonObject horario : objetos(sala, "agenda")) {
            String inicio = texto(horario, "start_time");
            if (hoje && "livre".equals(texto(horario, "slot_status")) && Horarios.INICIOS.contains(inicio)
                    && !LocalTime.parse(inicio).isAfter(agora.toLocalTime())) {
                continue;
            }
            JsonObject linha = horario.deepCopy();
            linha.addProperty("room_id", texto(sala, "room_id"));
            linha.addProperty("name", texto(sala, "name"));
            linhas.add(linha);
        }
        return linhas;
    }

    private static String avisoHoje(String date) {
        return date.equals(LocalDate.now(FUSO_SERVIDOR).toString())
                ? " Hoje: aulas que ja comecaram nao aparecem como vagas." : "";
    }

    private void checkAvailability() {
        String roomId = resSala.getText().trim();
        String date = resData.getText().trim();
        String inicio = valorOuVazio(resInicio);
        String fim = valorOuVazio(resFim);
        if (!dadosValidos(retornoReservas, ValidacaoSala.roomId(roomId), ValidacaoSala.date(date),
                ValidacaoSala.periodo(inicio, fim))) {
            return;
        }
        JsonObject req = requisicaoComToken("check_availability");
        req.addProperty("room_id", roomId);
        req.addProperty("date", date);
        req.addProperty("start_time", inicio);
        req.addProperty("end_time", fim);
        enviar(req, retornoReservas, resp -> {
            if (sucesso(resp)) {
                boolean livre = "true".equals(texto(resp, "available"));
                resDisponivel.setText((livre ? "SIM" : "NAO") + " - sala " + roomId + ", " + date + ", " + inicio
                        + " a " + fim + " (available \"" + texto(resp, "available") + "\")");
            } else {
                resDisponivel.setText("-");
            }
        });
    }

    private void createReservation() {
        String roomId = resSala.getText().trim();
        String date = resData.getText().trim();
        String inicio = valorOuVazio(resInicio);
        String fim = valorOuVazio(resFim);
        String topic = resTopico.getText().trim();
        String participants = resParticipantes.getText().trim();
        if (!dadosValidos(retornoReservas, ValidacaoSala.roomId(roomId), ValidacaoSala.date(date),
                ValidacaoSala.periodo(inicio, fim), ValidacaoSala.topic(topic),
                ValidacaoSala.participants(participants), inicioNoPassado(date, inicio))) {
            return;
        }
        JsonObject req = requisicaoComToken("create_reservation");
        req.addProperty("room_id", roomId);
        req.addProperty("date", date);
        req.addProperty("start_time", inicio);
        req.addProperty("end_time", fim);
        req.addProperty("topic", topic);
        req.addProperty("participants", participants);
        enviar(req, retornoReservas, resp -> {
            if (sucesso(resp)) {
                // Codigos de status: no 201 o cliente guarda o id devolvido
                String id = texto(resp, "reservation_id");
                resReservaId.setText(id);
                mostrar(retornoReservas, "sucesso", texto(resp, "status") + " - " + texto(resp, "message")
                        + " (reservation_id " + id + ")");
                resTopico.clear();
                resParticipantes.clear();
                resDisponivel.setText("-");
                resListReservations(true);
                resVerAgenda(true);
            } else {
                recarregarAgendaSeConflito(resp);
            }
        });
    }

    /**
     * Regra 9.3: reserva nao pode comecar no passado (hoje, so aulas que ainda nao comecaram). O servidor responderia
     * so "Dados da reserva em formato invalido"; o aviso local diz exatamente o motivo. Data ou horario invalidos ja
     * tem o seu proprio aviso, entao aqui nao reclama de novo.
     */
    private static String inicioNoPassado(String date, String inicio) {
        if (ValidacaoSala.date(date) != null || !Horarios.INICIOS.contains(inicio)) {
            return null;
        }
        boolean passou = !LocalDateTime.of(LocalDate.parse(date), LocalTime.parse(inicio))
                .isAfter(LocalDateTime.now(FUSO_SERVIDOR));
        return passou ? "Inicio no passado: a reserva precisa comecar depois de agora (hoje, so aulas que ainda nao "
                + "comecaram)." : null;
    }

    /** 409 de horario: recarrega a agenda do dia para o usuario ver as alternativas livres. */
    private void recarregarAgendaSeConflito(JsonObject resp) {
        if ("409".equals(texto(resp, "status")) && token != null) {
            resVerAgenda(true);
        }
    }

    private void resListReservations() {
        resListReservations(false);
    }

    /** list_reservations com scope "mine"; data e sala so vao quando preenchidas (protocolo 2.14). */
    private void resListReservations(boolean recarga) {
        String date = resMinhasData.getText().trim();
        String roomId = resMinhasSala.getText().trim();
        String[] problemas = {date.isEmpty() ? null : ValidacaoSala.date(date),
                roomId.isEmpty() ? null : ValidacaoSala.roomId(roomId)};
        if (recarga ? Arrays.stream(problemas).anyMatch(Objects::nonNull) : !dadosValidos(retornoReservas, problemas)) {
            return;
        }
        JsonObject req = requisicaoComToken("list_reservations");
        req.addProperty("scope", "mine");
        adicionarSePreenchido(req, "date", date);
        adicionarSePreenchido(req, "room_id", roomId);
        enviar(req, retornoReservas, recarga, resp -> {
            if (sucesso(resp)) {
                resTabelaMinhas.setItems(FXCollections.observableArrayList(objetos(resp, "reservations")));
                resContagemMinhas.setText("count: " + texto(resp, "count") + " reserva(s)");
            }
        });
    }

    private void readReservation() {
        String id = reservaAlvoValida();
        if (id == null) {
            return;
        }
        JsonObject req = requisicaoComToken("read_reservation");
        req.addProperty("reservation_id", id);
        enviar(req, retornoReservas, resp -> {
            limparLeituraReserva();
            if (sucesso(resp)) {
                resLidaId.setText(texto(resp, "reservation_id"));
                resLidaSala.setText(texto(resp, "name") + " (room_id " + texto(resp, "room_id") + ")");
                resLidaUsuario.setText(texto(resp, "user"));
                resLidaData.setText(texto(resp, "date"));
                resLidaHorario.setText(texto(resp, "start_time") + " a " + texto(resp, "end_time"));
                resLidaTopico.setText(texto(resp, "topic"));
                resLidaParticipantes.setText(texto(resp, "participants"));
                resLidaCriadaEm.setText(texto(resp, "created_at"));
            }
            recarregarReservasSeNaoEncontrada(resp);
        });
    }

    private void updateReservation() {
        String id = reservaAlvoValida();
        if (id == null) {
            return;
        }
        String inicio = valorOuVazio(resNovoInicio);
        String fim = valorOuVazio(resNovoFim);
        String topic = resNovoTopico.getText().trim();
        String participants = resNovosParticipantes.getText().trim();
        String novaSala = resNovaSala.getText().trim();
        String novaData = resNovaData.getText().trim();
        // Campo vazio significa "nao alterar", entao so os preenchidos sao conferidos (regra 2.11)
        if (!dadosValidos(retornoReservas,
                inicio.isEmpty() && fim.isEmpty() && topic.isEmpty() && participants.isEmpty() && novaSala.isEmpty()
                        && novaData.isEmpty() ? "Preencha pelo menos um campo para atualizar." : null,
                novaSala.isEmpty() ? null : ValidacaoSala.roomId(novaSala),
                novaData.isEmpty() ? null : ValidacaoSala.date(novaData),
                !inicio.isEmpty() && !fim.isEmpty() ? ValidacaoSala.periodo(inicio, fim) : null,
                topic.isEmpty() ? null : ValidacaoSala.topic(topic),
                participants.isEmpty() ? null : ValidacaoSala.participants(participants))) {
            return;
        }
        // Regra 9.10 (v2.10): room_id e date sao opcionais; so vao quando preenchidos, assim o cliente continua
        // funcionando com servidores ainda na v2.9.x, que recusam essas chaves
        JsonObject req = requisicaoComToken("update_reservation");
        req.addProperty("reservation_id", id);
        adicionarSePreenchido(req, "room_id", novaSala);
        adicionarSePreenchido(req, "date", novaData);
        req.addProperty("start_time", inicio);
        req.addProperty("end_time", fim);
        req.addProperty("topic", topic);
        req.addProperty("participants", participants);
        enviar(req, retornoReservas, resp -> {
            if (sucesso(resp)) {
                resNovoInicio.getSelectionModel().select(SEM_FILTRO);
                resNovoFim.getSelectionModel().select(SEM_FILTRO);
                resNovoTopico.clear();
                resNovosParticipantes.clear();
                resNovaSala.clear();
                resNovaData.clear();
                limparLeituraReserva();
                resListReservations(true);
                resVerAgenda(true);
            } else {
                recarregarAgendaSeConflito(resp);
            }
            recarregarReservasSeNaoEncontrada(resp);
        });
    }

    private void deleteReservation() {
        String id = reservaAlvoValida();
        if (id == null) {
            return;
        }
        Alert confirmacao = new Alert(Alert.AlertType.CONFIRMATION,
                "A reserva " + id + " sera cancelada e a sala liberada.", ButtonType.OK, ButtonType.CANCEL);
        confirmacao.setHeaderText("Cancelar a reserva " + id + "?");
        if (confirmacao.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            return;
        }
        JsonObject req = requisicaoComToken("delete_reservation");
        req.addProperty("reservation_id", id);
        enviar(req, retornoReservas, resp -> {
            if (sucesso(resp)) {
                resReservaId.clear();
                limparLeituraReserva();
                resListReservations(true);
                resVerAgenda(true);
            }
            recarregarReservasSeNaoEncontrada(resp);
        });
    }

    /** Codigos de status: no 404 o cliente informa e recarrega a listagem. */
    private void recarregarReservasSeNaoEncontrada(JsonObject resp) {
        if ("404".equals(texto(resp, "status")) && token != null) {
            resListReservations(true);
        }
    }

    private String reservaAlvoValida() {
        String id = resReservaId.getText().trim();
        return dadosValidos(retornoReservas, ValidacaoSala.reservationId(id)) ? id : null;
    }

    private void limparLeituraReserva() {
        for (Label l : new Label[] {resLidaId, resLidaSala, resLidaUsuario, resLidaData, resLidaHorario,
                resLidaTopico, resLidaParticipantes, resLidaCriadaEm}) {
            l.setText("-");
        }
    }

    /** Dados de reserva nao ficam na tela depois que a sessao termina. */
    private void limparDadosReservas() {
        resTabelaSalas.getItems().clear();
        resContagemSalas.setText("Ainda nao listado.");
        resTabelaAgenda.getItems().clear();
        resContagemAgenda.setText("Escolha a sala e a data e clique em Ver horarios do dia.");
        resTabelaMinhas.getItems().clear();
        resContagemMinhas.setText("Ainda nao listado.");
        for (TextField campo : new TextField[] {resFiltroData, resFiltroCapacidade, resSala, resData, resTopico,
                resParticipantes, resMinhasData, resMinhasSala, resReservaId, resNovoTopico, resNovosParticipantes,
                resNovaSala, resNovaData}) {
            campo.clear();
        }
        for (ComboBox<String> lista : List.of(resFiltroInicio, resFiltroFim, resInicio, resFim, resNovoInicio,
                resNovoFim)) {
            lista.getSelectionModel().select(SEM_FILTRO);
        }
        resDisponivel.setText("-");
        limparLeituraReserva();
        retornoReservas.setVisible(false);
        retornoReservas.setManaged(false);
    }

    private void readRoom() {
        String roomId = salaAlvoValida();
        if (roomId == null) {
            return;
        }
        String date = leituraData.getText().trim();
        if (!dadosValidos(retornoSalas, date.isEmpty() ? null : ValidacaoSala.date(date))) {
            return;
        }
        JsonObject req = requisicaoComToken("read_room");
        req.addProperty("room_id", roomId);
        adicionarSePreenchido(req, "date", date);
        enviar(req, retornoSalas, resp -> {
            limparLeituraSala();
            if (sucesso(resp)) {
                List<String> slots = GradeHorarios.lerSlots(resp);
                salaLidaId.setText(texto(resp, "room_id"));
                salaLidaNome.setText(texto(resp, "name"));
                salaLidaCapacidade.setText(texto(resp, "capacity"));
                salaLidaLocal.setText(texto(resp, "location"));
                salaLidaRecursos.setText(String.join(", ", recursos(resp)));
                salaLidaStatus.setText(statusLegivel(texto(resp, "room_status")));
                // Servidores de colegas ainda sem a versao 2.8 do protocolo podem nao mandar o campo
                salaLidaHorarios.setText(resp.has("slots") ? Horarios.resumo(slots) : "nao informado pelo servidor");
                if (!date.isEmpty()) {
                    // Agenda do dia (protocolo 8.5): reservation_id so vem para o admin e para o dono da reserva
                    tabelaAgenda.setItems(FXCollections.observableArrayList(objetos(resp, "agenda")));
                    contagemAgenda.setText(resp.has("agenda")
                            ? "Agenda de " + date + ": " + tabelaAgenda.getItems().size() + " horario(s) da sala nesse dia"
                            : "O servidor nao devolveu a agenda.");
                }
                // Prepara a atualizacao com os valores atuais
                editSalaNome.setText(texto(resp, "name"));
                editSalaCapacidade.setText(texto(resp, "capacity"));
                editSalaLocal.setText(texto(resp, "location"));
                editSalaRecursos.setText(String.join(", ", recursos(resp)));
                editSalaApagarRecursos.setSelected(false);
                editSalaStatus.getSelectionModel().select(NAO_ALTERAR);
                editSalaHorarios.marcar(slots);
                editSalaEnviarHorarios.setSelected(!slots.isEmpty());
            }
            recarregarSalasSeNaoEncontrada(resp);
        });
    }

    private void createRoom() {
        String name = novaSalaNome.getText();
        String capacity = novaSalaCapacidade.getText().trim();
        String location = novaSalaLocal.getText();
        // Protocolo 8.2: slots e obrigatorio, com pelo menos um horario
        if (!dadosValidos(retornoSalas, ValidacaoSala.name(name), ValidacaoSala.capacity(capacity),
                ValidacaoSala.location(location), ValidacaoSala.resources(listaRecursos(novaSalaRecursos.getText())),
                novaSalaHorarios.selecionados().isEmpty()
                        ? "Horarios: marque na grade pelo menos um horario em que a sala funciona." : null)) {
            return;
        }

        JsonObject req = requisicaoComToken("create_room");
        req.addProperty("name", name);
        req.addProperty("capacity", capacity);
        req.addProperty("location", location);
        req.add("resources", listaRecursos(novaSalaRecursos.getText()));
        req.add("slots", novaSalaHorarios.comoJson());
        enviar(req, retornoSalas, resp -> {
            if (sucesso(resp)) {
                // Aba "Codigos de Status": no 201 o cliente guarda o id devolvido
                salaAlvo.setText(texto(resp, "room_id"));
                novaSalaNome.clear();
                novaSalaCapacidade.clear();
                novaSalaLocal.clear();
                novaSalaRecursos.clear();
                novaSalaHorarios.limpar();
                listRooms(true);
            }
        });
    }

    private void updateRoom() {
        String roomId = salaAlvoValida();
        if (roomId == null) {
            return;
        }
        String name = editSalaNome.getText();
        String capacity = editSalaCapacidade.getText().trim();
        String location = editSalaLocal.getText();
        String status = editSalaStatus.getValue();
        String roomStatus = status == null || NAO_ALTERAR.equals(status) ? "" : status;
        // Campo vazio significa "nao alterar", entao so os preenchidos sao conferidos. Os horarios nao tem
        // como ser esvaziados: slots [] significa "nao alterar" (protocolo 8.7)
        boolean enviarSlots = editSalaEnviarHorarios.isSelected();
        // Regra 9.7: ["0"] apaga todos os recursos; senao a lista digitada ([] = nao alterar)
        boolean apagarRecursos = editSalaApagarRecursos.isSelected();
        JsonArray recursos = apagarRecursos ? new JsonArray() : listaRecursos(editSalaRecursos.getText());
        if (apagarRecursos) {
            recursos.add("0");
        }
        if (!dadosValidos(retornoSalas, name.isEmpty() ? null : ValidacaoSala.name(name),
                capacity.isEmpty() ? null : ValidacaoSala.capacity(capacity),
                location.isEmpty() ? null : ValidacaoSala.location(location),
                apagarRecursos ? null : ValidacaoSala.resources(recursos),
                enviarSlots && editSalaHorarios.selecionados().isEmpty()
                        ? "Horarios: marque pelo menos um horario, ou desmarque a caixa para manter os atuais." : null)) {
            return;
        }

        JsonObject req = requisicaoComToken("update_room");
        req.addProperty("room_id", roomId);
        req.addProperty("name", name);
        req.addProperty("capacity", capacity);
        req.addProperty("location", location);
        req.add("resources", recursos);
        req.addProperty("room_status", roomStatus);
        // Sem a caixa marcada a chave nao e enviada e o servidor mantem os horarios
        if (enviarSlots) {
            req.add("slots", editSalaHorarios.comoJson());
        }
        enviar(req, retornoSalas, resp -> {
            if (sucesso(resp)) {
                limparLeituraSala();
                // A sala ficou sem recursos: o campo acompanha (em branco = [] = manter, na proxima atualizacao)
                if (apagarRecursos) {
                    editSalaRecursos.clear();
                }
                editSalaApagarRecursos.setSelected(false);
                listRooms(true);
            }
            recarregarSalasSeNaoEncontrada(resp);
        });
    }

    private void deleteRoom() {
        String roomId = salaAlvoValida();
        if (roomId == null) {
            return;
        }
        Alert confirmacao = new Alert(Alert.AlertType.CONFIRMATION,
                "A sala " + roomId + " sera removida dos registros do servidor.", ButtonType.OK, ButtonType.CANCEL);
        confirmacao.setHeaderText("Excluir a sala " + roomId + "?");
        if (confirmacao.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
            return;
        }
        JsonObject req = requisicaoComToken("delete_room");
        req.addProperty("room_id", roomId);
        enviar(req, retornoSalas, resp -> {
            if (sucesso(resp)) {
                salaAlvo.clear();
                limparLeituraSala();
                listRooms(true);
            }
            recarregarSalasSeNaoEncontrada(resp);
        });
    }

    private void listReservations() {
        String roomId = salaAlvo.getText().trim();
        String date = agendaData.getText().trim();
        if (!dadosValidos(retornoSalas, roomId.isEmpty() ? null : ValidacaoSala.roomId(roomId),
                date.isEmpty() ? null : ValidacaoSala.date(date))) {
            return;
        }

        JsonObject req = requisicaoComToken("list_reservations");
        req.addProperty("scope", "all");
        adicionarSePreenchido(req, "date", date);
        adicionarSePreenchido(req, "room_id", roomId);
        enviar(req, retornoSalas, resp -> {
            if (sucesso(resp)) {
                tabelaReservas.setItems(FXCollections.observableArrayList(objetos(resp, "reservations")));
                contagemReservas.setText("count: " + texto(resp, "count") + " reserva(s)"
                        + (roomId.isEmpty() ? " em todas as salas" : " na sala " + roomId));
            }
        });
    }

    private void recarregarSalasSeNaoEncontrada(JsonObject resp) {
        if ("404".equals(texto(resp, "status")) && ehAdmin()) {
            listRooms(true);
        }
    }

    private String salaAlvoValida() {
        String roomId = salaAlvo.getText().trim();
        return dadosValidos(retornoSalas, ValidacaoSala.roomId(roomId)) ? roomId : null;
    }

    /** Recursos digitados separados por virgula, sem itens vazios; texto vazio vira []. */
    private static JsonArray listaRecursos(String texto) {
        JsonArray lista = new JsonArray();
        for (String item : texto.split(",")) {
            if (!item.isBlank()) {
                lista.add(item.trim());
            }
        }
        return lista;
    }

    private static List<String> recursos(JsonObject sala) {
        List<String> recursos = new ArrayList<>();
        JsonElement lista = sala.get("resources");
        if (lista != null && lista.isJsonArray()) {
            for (JsonElement item : lista.getAsJsonArray()) {
                if (item.isJsonPrimitive()) {
                    recursos.add(item.getAsString());
                }
            }
        }
        return recursos;
    }

    /** Itens objeto de um array da resposta (ex.: "rooms", "reservations"). */
    private static List<JsonObject> objetos(JsonObject resp, String chave) {
        List<JsonObject> itens = new ArrayList<>();
        JsonElement lista = resp.get(chave);
        if (lista != null && lista.isJsonArray()) {
            for (JsonElement item : lista.getAsJsonArray()) {
                if (item.isJsonObject()) {
                    itens.add(item.getAsJsonObject());
                }
            }
        }
        return itens;
    }

    /** room_status com o significado pedido na EP-2: active = livre, inactive = indisponivel. */
    private static String statusLegivel(String roomStatus) {
        return switch (roomStatus) {
            case "active" -> "active (livre)";
            case "inactive" -> "inactive (indisponivel)";
            default -> roomStatus;
        };
    }

    /** Lista com os horarios da tabela de aulas; o primeiro item (vazio) significa "sem filtro". */
    private static ComboBox<String> listaHorarios(List<String> horarios) {
        ComboBox<String> lista = new ComboBox<>(FXCollections.observableArrayList(SEM_FILTRO));
        lista.getItems().addAll(horarios);
        lista.getSelectionModel().select(SEM_FILTRO);
        lista.setMaxWidth(Double.MAX_VALUE);
        return lista;
    }

    private static String valorOuVazio(ComboBox<String> lista) {
        return lista.getValue() == null ? "" : lista.getValue();
    }

    private static void adicionarSePreenchido(JsonObject req, String chave, String valor) {
        if (!valor.isEmpty()) {
            req.addProperty(chave, valor);
        }
    }

    /** Aba "Codigos de Status": no 404 o cliente informa e recarrega a listagem. */
    private void recarregarSeNaoEncontrado(JsonObject resp) {
        if ("404".equals(texto(resp, "status")) && ehAdmin()) {
            adminListUsers(true);
        }
    }

    /** Usuario alvo digitado, em minusculas como o servidor grava (protocolo 2.12); null se invalido. */
    private String alvoValido() {
        String usuarioAlvo = alvo.getText().trim().toLowerCase(Locale.ROOT);
        return dadosValidos(retornoAdmin, ValidacaoCadastro.targetUser(usuarioAlvo)) ? usuarioAlvo : null;
    }

    /** Envia a linha digitada sem alteracoes, para testar como o servidor reage. */
    private void jsonManual() {
        String linha = campoJsonManual.getText();
        if (linha.isBlank()) {
            return;
        }
        executar(() -> trocar(c -> c.enviarTexto(linha)), resp -> {
            if (resp != null) {
                tratarStatusGeral(resp);
            }
        });
    }

    private void conectar() {
        executar(() -> {
            conectarSeNecessario();
            return null;
        }, r -> {
        });
    }

    // ------------------------------------------------------------------ rede

    /** Envia a requisicao na thread de rede e trata a resposta na thread da interface. */
    private void enviar(JsonObject requisicao, Label retorno, Consumer<JsonObject> aoResponder) {
        enviar(requisicao, retorno, false, aoResponder);
    }

    /** @param recarga listagem automatica: a resposta so aparece no retorno se nao for sucesso */
    private void enviar(JsonObject requisicao, Label retorno, boolean recarga, Consumer<JsonObject> aoResponder) {
        executar(() -> trocar(c -> c.enviar(requisicao)), resp -> {
            if (resp == null) {
                return;
            }
            if (!recarga || !sucesso(resp)) {
                mostrarResposta(retorno, resp);
            }
            aoResponder.accept(resp);
            tratarStatusGeral(resp);
        });
    }

    @FunctionalInterface
    private interface TarefaRede {
        JsonObject executar() throws IOException;
    }

    /** Escrita de uma requisicao na conexao; pode ser repetida numa conexao nova. */
    @FunctionalInterface
    private interface EnvioRede {
        void enviar(ConexaoJson conexao) throws IOException;
    }

    /**
     * Envia a requisicao e le a resposta (chamado na thread de rede). Se a conexao que ja estava aberta
     * caiu antes da resposta (ex.: o servidor fechou por 300 s de inatividade), abre outra e reenvia
     * a mesma requisicao, com o mesmo token, uma unica vez (protocolo 1.11).
     */
    private JsonObject trocar(EnvioRede envio) throws IOException {
        if (conexao != null) {
            String linha = null;
            try {
                envio.enviar(conexao);
                linha = conexao.receber();
            } catch (ConexaoJson.MensagemMuitoGrandeException e) {
                avisar(RESPOSTA_GRANDE);
                return null;
            } catch (IOException e) {
                // A conexao antiga caiu; reconecta abaixo
            }
            if (linha != null) {
                return interpretar(linha);
            }
            desconectar();
            evento("A conexao caiu antes da resposta. Reconectando para reenviar a requisicao (protocolo 1.11).");
        }
        conectarSeNecessario();
        envio.enviar(conexao);
        return receber();
    }

    private void executar(TarefaRede tarefa, Consumer<JsonObject> aoTerminar) {
        String ip = campoIp.getText().trim();
        String porta = campoPorta.getText().trim();
        pendentes++;
        ocupado.set(true);
        rede.submit(() -> {
            JsonObject resultado = null;
            String falha = null;
            try {
                enderecoAtual = new String[] {ip, porta};
                resultado = tarefa.executar();
            } catch (UnknownHostException e) {
                falha = "Servidor " + ip + " nao encontrado.";
                desconectar();
            } catch (NumberFormatException e) {
                falha = "Porta invalida. O valor deve ser um numero.";
            } catch (IOException | IllegalArgumentException e) {
                falha = "Erro de comunicacao com " + ip + ":" + porta + ": " + e.getMessage();
                desconectar();
            }
            JsonObject r = resultado;
            String f = falha;
            Platform.runLater(() -> {
                pendentes--;
                ocupado.set(pendentes > 0);
                if (f != null) {
                    System.err.println(f);
                    painelJson.evento("", f);
                    mostrar(retornoAtual(), "erro", f);
                }
                aoTerminar.accept(r);
            });
        });
    }

    private void conectarSeNecessario() throws IOException {
        if (conexao != null) {
            return;
        }
        String ip = enderecoAtual[0];
        int porta = Integer.parseInt(enderecoAtual[1]);
        if (ip.isEmpty()) {
            throw new UnknownHostException("IP vazio");
        }
        System.out.println("Conectando com " + ip + ":" + porta + "...");
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress(ip, porta), 5000);
        conexao = new ConexaoJson(socket, "Cliente", false);
        conexao.setOuvinte((direcao, texto) -> Platform.runLater(() -> painelJson.mensagem("", direcao, texto)));
        String endereco = ip + ":" + porta;
        Platform.runLater(() -> {
            conectado.set(true);
            indicadorConexao.setText("Conectado a " + endereco);
            indicadorConexao.getStyleClass().add("ativo");
            painelJson.evento("", "Conectado a " + endereco);
            // Token de outro servidor nao vale aqui
            if (token != null && !endereco.equals(servidorDoToken)) {
                descartarToken();
            }
        });
    }

    /** Le a resposta; devolve null (e avisa) se o servidor fechou a conexao ou mandou algo que nao e JSON. */
    private JsonObject receber() throws IOException {
        String linha;
        try {
            linha = conexao.receber();
        } catch (ConexaoJson.MensagemMuitoGrandeException e) {
            avisar(RESPOSTA_GRANDE);
            return null;
        }
        if (linha == null) {
            desconectar();
            avisar("O servidor encerrou a conexao sem responder. Ela sera reaberta na proxima operacao.");
            return null;
        }
        return interpretar(linha);
    }

    private JsonObject interpretar(String linha) {
        try {
            return Json.parseObjeto(linha);
        } catch (JsonParseException e) {
            avisar("Resposta do servidor nao e um JSON valido.");
            return null;
        }
    }

    /** Registra no console e no painel de mensagens, sem marcar erro no formulario. */
    private void evento(String texto) {
        System.out.println(texto);
        Platform.runLater(() -> painelJson.evento("", texto));
    }

    private void avisar(String texto) {
        System.out.println(texto);
        Platform.runLater(() -> {
            painelJson.evento("", texto);
            mostrar(retornoAtual(), "erro", texto);
        });
    }

    /** Fecha o socket (chamado na thread de rede). O token continua em memoria (protocolo 1.9). */
    private void desconectar() {
        if (conexao != null) {
            try {
                conexao.close();
            } catch (IOException ignored) {
                // A conexao ja esta sendo descartada
            }
            conexao = null;
        }
        Platform.runLater(() -> {
            conectado.set(false);
            indicadorConexao.setText(SEM_CONEXAO);
            indicadorConexao.getStyleClass().remove("ativo");
        });
    }

    // ------------------------------------------------------------------ sessao e status

    /** Reacoes da aba "Codigos de Status" que valem para qualquer operacao. */
    private void tratarStatusGeral(JsonObject resp) {
        String status = texto(resp, "status");
        String op = texto(resp, "op");
        // 401: descarta o token local e volta para a tela de login (no login, apenas credenciais erradas)
        if ("401".equals(status) && token != null && !"login_response".equals(op)) {
            encerrarSessao("Sessao descartada (401). Faca login novamente.");
        }
    }

    private void encerrarSessao(String motivo) {
        descartarToken();
        abas.getSelectionModel().select(abaLogin);
        mostrar(retornoLogin, "info", motivo);
    }

    private void descartarToken() {
        token = null;
        role = null;
        servidorDoToken = null;
        meuUsuario = null;
        limparDadosLidos();
        limparDadosReservas();
        atualizarSessao();
    }

    private boolean ehAdmin() {
        return token != null && "admin".equals(role);
    }

    /** Ajusta a tela ao estado da sessao; a aba de administracao so existe para sessao de admin. */
    private void atualizarSessao() {
        logado.set(token != null);
        if (ehAdmin()) {
            for (Tab aba : new Tab[] {abaAdmin, abaSalas}) {
                if (!abas.getTabs().contains(aba)) {
                    abas.getTabs().add(aba);
                }
            }
        } else if (abas.getTabs().removeAll(abaAdmin, abaSalas)) {
            limparDadosAdmin();
        }
        indicadorSessao.getStyleClass().remove("ativo");
        if (token == null) {
            indicadorSessao.setText("Sem sessao");
        } else {
            indicadorSessao.setText("Logado" + (role == null || role.isEmpty() ? "" : " (" + role + ")"));
            indicadorSessao.getStyleClass().add("ativo");
        }
    }

    private void limparDadosLidos() {
        for (Label l : new Label[] {lidoUsuario, lidoEmail, lidoPerfil, lidoCriadoEm}) {
            l.setText("-");
        }
    }

    private void limparLeituraAdmin() {
        for (Label l : new Label[] {adminLidoUsuario, adminLidoEmail, adminLidoPerfil, adminLidoCriadoEm}) {
            l.setText("-");
        }
    }

    /** Dados de outros usuarios nao ficam na tela depois que a sessao de admin termina. */
    private void limparDadosAdmin() {
        tabelaUsuarios.getItems().clear();
        contagemUsuarios.setText("Ainda nao listado.");
        alvo.clear();
        adminNovoUsuario.clear();
        adminNovaSenha.clear();
        adminNovoPerfil.getSelectionModel().select(NAO_ALTERAR);
        limparLeituraAdmin();
        // Aba Salas
        tabelaSalas.getItems().clear();
        contagemSalas.setText("Ainda nao listado.");
        tabelaReservas.getItems().clear();
        contagemReservas.setText("Ainda nao listado.");
        for (TextField campo : new TextField[] {filtroData, filtroCapacidade, salaAlvo, leituraData,
                novaSalaNome, novaSalaCapacidade, novaSalaLocal, novaSalaRecursos, editSalaNome, editSalaCapacidade,
                editSalaLocal, editSalaRecursos, agendaData}) {
            campo.clear();
        }
        filtroInicio.getSelectionModel().select(SEM_FILTRO);
        filtroFim.getSelectionModel().select(SEM_FILTRO);
        novaSalaHorarios.limpar();
        editSalaHorarios.limpar();
        editSalaEnviarHorarios.setSelected(false);
        editSalaStatus.getSelectionModel().select(NAO_ALTERAR);
        limparLeituraSala();
        for (Label retorno : new Label[] {retornoAdmin, retornoSalas}) {
            retorno.setVisible(false);
            retorno.setManaged(false);
        }
    }

    private void limparLeituraSala() {
        for (Label l : new Label[] {salaLidaId, salaLidaNome, salaLidaCapacidade, salaLidaLocal, salaLidaRecursos,
                salaLidaStatus, salaLidaHorarios}) {
            l.setText("-");
        }
        tabelaAgenda.getItems().clear();
        contagemAgenda.setText("Informe uma data para ver a agenda do dia.");
    }

    private String enderecoInformado() {
        return campoIp.getText().trim() + ":" + campoPorta.getText().trim();
    }

    private Label retornoAtual() {
        Tab atual = abas.getSelectionModel().getSelectedItem();
        if (atual == abaConta) {
            return retornoConta;
        }
        if (atual == abaSalas) {
            return retornoSalas;
        }
        if (atual == abaReservas) {
            return retornoReservas;
        }
        return atual == abaAdmin ? retornoAdmin : retornoLogin;
    }

    private void mostrarResposta(Label retorno, JsonObject resp) {
        String status = texto(resp, "status");
        String texto = status + " - " + texto(resp, "message");
        System.out.println(">> " + texto);
        // Na aba Reservas, os erros ganham uma linha explicando a causa provavel e o que fazer
        String dica = retorno == retornoReservas && !status.startsWith("2") ? DICAS_RESERVA.get(texto(resp, "message"))
                : null;
        mostrar(retorno, status.startsWith("2") ? "sucesso" : "erro", dica == null ? texto : texto + "\n" + dica);
    }

    /**
     * Codigos de status: 400 "mostra o erro", 403 "informa o motivo", 404 "informa e recarrega", 409 "mostra o
     * conflito e oferece alternativa". As messages do protocolo sao curtas; a dica diz o que conferir.
     */
    private static final java.util.Map<String, String> DICAS_RESERVA = java.util.Map.ofEntries(
            java.util.Map.entry("Dados da reserva em formato invalido", "Confira: participantes ate a capacidade da "
                    + "sala; inicio e fim de aula, com o fim depois do inicio; a data e o inicio ainda nao passaram "
                    + "(hoje, so aulas que ainda nao comecaram)."),
            java.util.Map.entry("Dados em formato invalido", "Confira a sala, a data e o periodo informados."),
            java.util.Map.entry("Filtros em formato invalido", "Confira os filtros (ou deixe-os em branco)."),
            java.util.Map.entry("Nenhum dado para atualizar", "Preencha pelo menos um campo para alterar."),
            java.util.Map.entry("Sala ja reservada no periodo solicitado", "Outra reserva ja ocupa parte desse "
                    + "periodo. A agenda do dia foi recarregada em \"Disponibilidade da sala\": escolha um horario "
                    + "livre ou outra sala."),
            java.util.Map.entry("Horario fora do funcionamento da sala", "A sala nao funciona em todas as aulas desse "
                    + "periodo nesse dia da semana. Veja os horarios da sala em \"Disponibilidade da sala\"."),
            java.util.Map.entry("Sala indisponivel para reserva", "A sala esta inativa (manutencao ou limpeza). "
                    + "Escolha outra sala."),
            java.util.Map.entry("Reserva ja encerrada", "Reservas que ja terminaram nao podem ser alteradas nem "
                    + "canceladas."),
            java.util.Map.entry("Permissao insuficiente", "Voce so pode alterar ou cancelar as suas proprias "
                    + "reservas, e so ler as suas."),
            java.util.Map.entry("Reserva nao encontrada", "Ela pode ter sido cancelada. A lista \"Minhas reservas\" "
                    + "foi recarregada."),
            java.util.Map.entry("Sala nao encontrada", "Confira o room_id na lista de salas."),
            java.util.Map.entry("Erro interno do servidor", "Falha no servidor; a sessao continua. Tente de novo."));

    private static void mostrar(Label retorno, String tipo, String texto) {
        retorno.getStyleClass().removeAll("sucesso", "erro", "info");
        retorno.getStyleClass().add(tipo);
        retorno.setText(texto);
        retorno.setVisible(true);
        retorno.setManaged(true);
    }

    /** Mostra os problemas encontrados e devolve false se algum campo estiver fora do formato. */
    private static boolean dadosValidos(Label retorno, String... problemas) {
        StringBuilder texto = new StringBuilder();
        for (String problema : problemas) {
            if (problema != null) {
                texto.append(texto.isEmpty() ? "" : "\n").append(problema);
            }
        }
        if (texto.isEmpty()) {
            return true;
        }
        mostrar(retorno, "erro", texto + "\nNada foi enviado ao servidor.");
        return false;
    }

    private static boolean sucesso(JsonObject resp) {
        return texto(resp, "status").startsWith("2");
    }

    private JsonObject requisicao(String op) {
        JsonObject req = new JsonObject();
        req.addProperty("op", op);
        return req;
    }

    private JsonObject requisicaoComToken(String op) {
        JsonObject req = requisicao(op);
        req.addProperty("token", token);
        return req;
    }

    /** Valor string de um campo da resposta; tolera servidores que omitam o campo. */
    private static String texto(JsonObject obj, String chave) {
        JsonElement valor = obj.get(chave);
        return valor != null && valor.isJsonPrimitive() ? valor.getAsString() : "";
    }

    // ------------------------------------------------------------------ componentes

    private Button botao(String texto, Runnable acao) {
        Button b = new Button(texto);
        // Sem isso o '_' de "read_user" seria tratado como atalho de teclado e sumiria do rotulo
        b.setMnemonicParsing(false);
        b.setOnAction(e -> acao.run());
        b.disableProperty().bind(ocupado);
        return b;
    }

    private static GridPane formulario(Object... rotuloECampo) {
        GridPane grade = new GridPane();
        grade.setHgap(10);
        grade.setVgap(8);
        ColumnConstraints colRotulo = new ColumnConstraints(90);
        ColumnConstraints colCampo = new ColumnConstraints();
        colCampo.setHgrow(Priority.ALWAYS);
        grade.getColumnConstraints().addAll(colRotulo, colCampo);
        for (int i = 0; i < rotuloECampo.length; i += 2) {
            grade.addRow(i / 2, new Label(rotuloECampo[i] + ":"), (Node) rotuloECampo[i + 1]);
        }
        return grade;
    }

    private static VBox cartao(String titulo, String subtitulo, Node... conteudo) {
        Label t = new Label(titulo);
        t.getStyleClass().add("titulo-secao");
        Label s = new Label(subtitulo);
        s.getStyleClass().add("subtitulo");
        s.setWrapText(true);
        VBox cartao = new VBox(t, s, new Separator());
        cartao.getChildren().addAll(conteudo);
        cartao.getStyleClass().add("cartao");
        return cartao;
    }

    /** Coluna que mostra um campo de cada objeto JSON da lista (ex.: "user" de admin_list_users). */
    private static TableColumn<JsonObject, String> colunaJson(String chave, double largura) {
        return coluna(chave, largura, o -> texto(o, chave));
    }

    /** Coluna com um valor calculado a partir de cada objeto JSON da lista. */
    private static TableColumn<JsonObject, String> coluna(String titulo, double largura,
                                                          Function<JsonObject, String> valor) {
        TableColumn<JsonObject, String> coluna = new TableColumn<>(titulo);
        coluna.setPrefWidth(largura);
        coluna.setCellValueFactory(c -> new SimpleStringProperty(valor.apply(c.getValue())));
        return coluna;
    }

    /**
     * Aba rolavel com a mensagem de retorno fixa no topo: fica visivel mesmo com a aba rolada ate o fim
     * (ex.: o aviso de dados invalidos do cartao "Cadastrar sala", que fica no fim da aba Salas).
     */
    private static VBox comRetornoFixo(Label retorno, Node conteudo) {
        ScrollPane rolagem = rolavel(conteudo);
        VBox.setVgrow(rolagem, Priority.ALWAYS);
        VBox.setMargin(retorno, new Insets(8, 12, 4, 12));
        return new VBox(retorno, rolagem);
    }

    private static ScrollPane rolavel(Node conteudo) {
        ScrollPane rolagem = new ScrollPane(conteudo);
        rolagem.setFitToWidth(true);
        return rolagem;
    }

    private static Label retorno() {
        Label l = new Label();
        l.getStyleClass().add("retorno");
        l.setMaxWidth(Double.MAX_VALUE);
        // Dicas longas quebram linha em vez de serem cortadas com "...". Sem o minHeight, o VBox da aba encolhe o
        // aviso ate uma linha (a area rolavel embaixo pede toda a altura) e o resto da mensagem some
        l.setWrapText(true);
        l.setMinHeight(Region.USE_PREF_SIZE);
        l.setVisible(false);
        l.setManaged(false);
        return l;
    }

    private static Label valorLido() {
        Label l = new Label("-");
        l.getStyleClass().add("valor-lido");
        return l;
    }
}
