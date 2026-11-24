package br.edu.utfpr.sd.servidor;

import br.edu.utfpr.sd.comum.ConexaoJson.Direcao;
import br.edu.utfpr.sd.comum.Json;
import br.edu.utfpr.sd.gui.PainelJson;
import br.edu.utfpr.sd.gui.PainelJson.Linha;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import java.io.IOException;
import java.net.BindException;
import java.net.Inet4Address;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.ServerSocket;
import java.sql.SQLException;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import javafx.animation.Animation;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.IntegerProperty;
import javafx.beans.property.SimpleIntegerProperty;
import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.SplitPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

/**
 * Interface grafica do servidor: pede a porta, inicia o servidor e monitora as threads.
 * A aba principal mostra as threads ativas, a conversa de cada uma e a comunicacao de todas;
 * a aba "Banco de dados" mostra as tabelas do SQLite (usuarios, salas, reservas...) e as duas listas de tokens ativos.
 */
public class ServidorApp extends Application {

    private static final String ARQUIVO_BANCO = "agenda.db";
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm:ss");

    /** Estado de uma thread de atendimento, como exibido na tabela. */
    public static final class InfoThread {
        final TratadorCliente tratador;
        final String nome;
        final String remoto;
        final String inicio = LocalTime.now().format(HORA);
        final StringProperty estado = new SimpleStringProperty("Ativa");
        final StringProperty usuario = new SimpleStringProperty("-");
        final StringProperty ultimaOp = new SimpleStringProperty("-");
        final StringProperty ultimoStatus = new SimpleStringProperty("-");
        final IntegerProperty mensagens = new SimpleIntegerProperty();
        final ObservableList<Linha> conversa = FXCollections.observableArrayList();
        boolean ativa = true;
        // Email enviado no ultimo login, confirmado quando a resposta vier com 200
        String emailPendente;

        InfoThread(TratadorCliente tratador) {
            this.tratador = tratador;
            this.nome = tratador.getName();
            this.remoto = tratador.getRemoto();
        }
    }

    private final ObservableList<InfoThread> threads = FXCollections.observableArrayList();
    private final IntegerProperty threadsAtivas = new SimpleIntegerProperty();
    private final IntegerProperty totalConexoes = new SimpleIntegerProperty();
    private final IntegerProperty totalMensagens = new SimpleIntegerProperty();

    private final PainelJson painelGeral = new PainelJson("Comunicacao de todas as threads");
    private final PainelJson painelThread = new PainelJson("Conversa da thread selecionada");
    private final TableView<InfoThread> tabela = new TableView<>(threads);

    private final TextField campoPorta = new TextField();
    private final Button botaoIniciar = new Button("Iniciar servidor");
    private final Button botaoParar = new Button("Parar");
    private final Label indicador = new Label("Parado");

    // Tabela do banco exibida na aba "Banco de dados" (escolhida no seletor)
    private final TableView<List<String>> tabelaUsuarios = new TableView<>();
    private final ComboBox<String> seletorTabela = new ComboBox<>(FXCollections.observableArrayList(BancoDados.TABELAS));
    private final Label resumoBanco = new Label("Ainda nao lido.");
    // Colunas da ultima leitura, para achar o "id" da linha selecionada
    private List<String> colunasBanco = List.of();
    private boolean bancoLido;
    private final TableView<BancoDados.Sessao> tabelaAdmins = new TableView<>();
    private final TableView<BancoDados.Sessao> tabelaSessoesUsuarios = new TableView<>();
    private final Label tituloAdmins = new Label("Whitelist de admin - tokens de administradores");
    private final Label tituloUsuarios = new Label("Tokens de usuarios comuns");

    // Painel "Usuarios logados" (item h da versao final): atualizado a cada mudanca nas listas de tokens
    private final TableView<BancoDados.Logado> tabelaLogados = new TableView<>();
    private final Label resumoLogados = new Label("0 usuario(s) logado(s)");
    private final AtomicBoolean atualizacaoPendente = new AtomicBoolean();
    // Pega as sessoes que expiram por 30 min sem uso (nao ha evento nesse caso)
    private final Timeline relogioLogados = new Timeline(new KeyFrame(Duration.seconds(5), e -> atualizarLogados()));

    private BancoDados banco;
    private ServerSocket serverSocket;

    @Override
    public void start(Stage palco) {
        BorderPane abaServidor = new BorderPane();
        abaServidor.setTop(barraTopo());
        abaServidor.setCenter(areaMonitor());

        Tab servidor = new Tab("Servidor", abaServidor);
        Tab bancoDados = new Tab("Banco de dados", abaBanco());
        // Primeira leitura do banco quando a aba e aberta pela primeira vez; depois, so pelo botao
        bancoDados.setOnSelectionChanged(e -> {
            if (bancoDados.isSelected() && !bancoLido) {
                atualizarBanco();
            }
        });
        TabPane raiz = new TabPane(servidor, bancoDados);
        raiz.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);

        Scene cena = new Scene(raiz, 1200, 780);
        cena.getStylesheets().add(PainelJson.class.getResource("estilo.css").toExternalForm());
        palco.setTitle("Servidor - Agendamento de Salas");
        palco.setScene(cena);
        palco.setMinWidth(900);
        palco.setMinHeight(600);
        palco.show();
        campoPorta.requestFocus();
        relogioLogados.setCycleCount(Animation.INDEFINITE);
        relogioLogados.play();
    }

    @Override
    public void stop() {
        relogioLogados.stop();
        pararServidor();
    }

    // ------------------------------------------------------------------ layout

    /**
     * Barra superior responsiva: os grupos (IP, porta, botoes, estado e contadores) nunca encolhem com "...";
     * quando a janela fica estreita (ex.: meia tela, 900 px), os que nao cabem descem para a linha de baixo.
     */
    private FlowPane barraTopo() {
        // IP desta maquina, para informar aos colegas que vao conectar
        List<String[]> ips = meusIps();
        Label ip = new Label("IP: " + (ips.isEmpty() ? "sem rede"
                : String.join("  |  ", ips.stream().map(i -> i[0]).toList())));
        ip.getStyleClass().add("indicador");
        if (!ips.isEmpty()) {
            ip.setTooltip(new Tooltip(String.join("\n", ips.stream().map(i -> i[0] + " (" + i[1] + ")").toList())));
        }

        Label rotulo = new Label("Porta:");
        campoPorta.setPromptText("ex.: 23456");
        campoPorta.setPrefColumnCount(7);
        campoPorta.setOnAction(e -> iniciarServidor());

        botaoIniciar.getStyleClass().add("botao-principal");
        botaoIniciar.setOnAction(e -> iniciarServidor());
        botaoParar.setOnAction(e -> pararServidor());
        botaoParar.setDisable(true);
        indicador.getStyleClass().add("indicador");

        HBox porta = new HBox(6, rotulo, campoPorta);
        porta.setAlignment(Pos.CENTER_LEFT);
        HBox botoes = new HBox(6, botaoIniciar, botaoParar);
        HBox metricas = new HBox(metrica(threadsAtivas, "threads ativas"),
                metrica(totalConexoes, "conexoes desde o inicio"),
                metrica(totalMensagens, "mensagens JSON"));

        FlowPane barra = new FlowPane(10, 6, ip, porta, botoes, indicador, metricas);
        barra.setAlignment(Pos.CENTER_LEFT);
        barra.setRowValignment(javafx.geometry.VPos.CENTER);
        for (Region item : new Region[] {ip, rotulo, campoPorta, botaoIniciar, botaoParar, indicador, porta, botoes,
                metricas}) {
            item.setMinWidth(Region.USE_PREF_SIZE);
        }
        barra.getStyleClass().add("barra-topo");
        return barra;
    }

    /** IPv4 das interfaces de rede ativas (sem a loopback), como {ip, nome da interface}. */
    private static List<String[]> meusIps() {
        List<String[]> ips = new ArrayList<>();
        try {
            for (NetworkInterface rede : NetworkInterface.networkInterfaces().toList()) {
                if (!rede.isUp() || rede.isLoopback() || rede.isVirtual()) {
                    continue;
                }
                rede.inetAddresses()
                        .filter(Inet4Address.class::isInstance)
                        .forEach(endereco -> ips.add(new String[] {endereco.getHostAddress(), rede.getDisplayName()}));
            }
        } catch (SocketException e) {
            System.err.println("Nao foi possivel ler o IP da maquina: " + e.getMessage());
        }
        return ips;
    }

    private VBox metrica(IntegerProperty valor, String rotulo) {
        Label numero = new Label();
        numero.textProperty().bind(valor.asString());
        numero.getStyleClass().add("metrica");
        Label legenda = new Label(rotulo);
        legenda.getStyleClass().add("metrica-rotulo");
        legenda.setMinWidth(Region.USE_PREF_SIZE);
        VBox caixa = new VBox(numero, legenda);
        caixa.setMinWidth(Region.USE_PREF_SIZE);
        caixa.setAlignment(Pos.CENTER);
        caixa.setPadding(new Insets(0, 10, 0, 10));
        return caixa;
    }

    private SplitPane areaMonitor() {
        SplitPane esquerda = new SplitPane(painelThreads(), painelLogados());
        esquerda.setOrientation(Orientation.VERTICAL);
        esquerda.setDividerPositions(0.58);
        SplitPane superior = new SplitPane(esquerda, painelThread);
        superior.setDividerPositions(0.52);

        SplitPane area = new SplitPane(superior, painelGeral);
        area.setOrientation(Orientation.VERTICAL);
        area.setDividerPositions(0.55);
        area.setPadding(new Insets(8));
        return area;
    }

    private VBox painelThreads() {
        Label titulo = new Label("Threads de atendimento");
        titulo.getStyleClass().add("titulo-secao");
        Label resumo = new Label();
        resumo.getStyleClass().add("contador");
        resumo.textProperty().bind(Bindings.createStringBinding(
                () -> threadsAtivas.get() + " ativa(s) de " + threads.size() + " listada(s)", threadsAtivas, threads));

        tabela.setPlaceholder(new Label("Nenhum cliente conectado."));
        tabela.getColumns().add(coluna("Thread", 75, i -> new SimpleStringProperty(i.nome)));
        tabela.getColumns().add(coluna("Cliente (ip:porta)", 140, i -> new SimpleStringProperty(i.remoto)));
        tabela.getColumns().add(coluna("Estado", 80, i -> i.estado));
        tabela.getColumns().add(coluna("Usuario logado", 170, i -> i.usuario));
        tabela.getColumns().add(coluna("Ultima op", 110, i -> i.ultimaOp));
        tabela.getColumns().add(coluna("Status", 60, i -> i.ultimoStatus));
        tabela.getColumns().add(coluna("Msgs", 50, i -> i.mensagens.asString()));
        tabela.getColumns().add(coluna("Desde", 70, i -> new SimpleStringProperty(i.inicio)));
        // Colunas com largura propria: se a janela estreitar (meia tela), aparece a rolagem horizontal
        tabela.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        tabela.setRowFactory(t -> new TableRow<>() {
            @Override
            protected void updateItem(InfoThread info, boolean vazia) {
                super.updateItem(info, vazia);
                getStyleClass().remove("encerrada");
                if (!vazia && info != null && !info.ativa) {
                    getStyleClass().add("encerrada");
                }
            }
        });
        tabela.getSelectionModel().selectedItemProperty().addListener((obs, antes, info) -> mostrarThread(info));
        VBox.setVgrow(tabela, Priority.ALWAYS);

        Button desconectar = new Button("Desconectar cliente");
        desconectar.disableProperty().bind(tabela.getSelectionModel().selectedItemProperty().isNull());
        desconectar.setOnAction(e -> {
            InfoThread info = tabela.getSelectionModel().getSelectedItem();
            if (info != null && info.ativa) {
                info.tratador.encerrar();
            }
        });
        Button removerEncerradas = new Button("Remover encerradas");
        removerEncerradas.setOnAction(e -> threads.removeIf(i -> !i.ativa));

        Region espaco = new Region();
        HBox.setHgrow(espaco, Priority.ALWAYS);
        HBox cabecalho = new HBox(8, titulo, espaco, resumo);
        cabecalho.setAlignment(Pos.CENTER_LEFT);
        HBox acoes = new HBox(8, desconectar, removerEncerradas);

        VBox painel = new VBox(6, cabecalho, tabela, acoes);
        painel.getStyleClass().add("painel-json");
        painel.setPadding(new Insets(8));
        return painel;
    }

    /**
     * Lista de usuarios logados (sessoes ativas nas duas listas de tokens), sempre atualizada: muda na hora com
     * login, logout, queda de conexao, remocao de conta, promocao ou rebaixamento, e a cada 5 s pega as expiracoes.
     */
    private VBox painelLogados() {
        Label titulo = new Label("Usuarios logados");
        titulo.getStyleClass().add("titulo-secao");
        resumoLogados.getStyleClass().add("contador");

        tabelaLogados.setPlaceholder(new Label("Nenhum usuario logado."));
        TableColumn<BancoDados.Logado, String> user = colunaLogado("user", 100, BancoDados.Logado::user);
        TableColumn<BancoDados.Logado, String> email = colunaLogado("email", 170, BancoDados.Logado::email);
        TableColumn<BancoDados.Logado, String> perfil = colunaLogado("perfil", 60, BancoDados.Logado::role);
        TableColumn<BancoDados.Logado, String> uso = colunaLogado("ultimo uso", 80, BancoDados.Logado::ultimoUso);
        TableColumn<BancoDados.Logado, String> token = colunaLogado("token", 110,
                l -> l.token().substring(0, 12) + "...");
        tabelaLogados.getColumns().addAll(List.of(user, email, perfil, uso, token));
        tabelaLogados.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        VBox.setVgrow(tabelaLogados, Priority.ALWAYS);

        Region espaco = new Region();
        HBox.setHgrow(espaco, Priority.ALWAYS);
        HBox cabecalho = new HBox(8, titulo, espaco, resumoLogados);
        cabecalho.setAlignment(Pos.CENTER_LEFT);
        VBox painel = new VBox(6, cabecalho, tabelaLogados);
        painel.getStyleClass().add("painel-json");
        painel.setPadding(new Insets(8));
        return painel;
    }

    private static TableColumn<BancoDados.Logado, String> colunaLogado(String titulo, double largura,
                                                                      Function<BancoDados.Logado, String> valor) {
        TableColumn<BancoDados.Logado, String> coluna = new TableColumn<>(titulo);
        coluna.setPrefWidth(largura);
        coluna.setCellValueFactory(c -> new SimpleStringProperty(valor.apply(c.getValue())));
        return coluna;
    }

    /** Chamado pelas threads dos clientes a cada mudanca de sessao; junta as mudancas numa unica releitura. */
    private void agendarAtualizacaoLogados() {
        if (atualizacaoPendente.compareAndSet(false, true)) {
            Platform.runLater(() -> {
                atualizacaoPendente.set(false);
                atualizarLogados();
            });
        }
    }

    /** Rele as sessoes ativas (tokens vencidos saem das listas nessa leitura). */
    private void atualizarLogados() {
        if (banco == null) {
            return;
        }
        List<BancoDados.Logado> logados;
        try {
            logados = banco.usuariosLogados();
        } catch (SQLException e) {
            System.err.println("Nao foi possivel ler os usuarios logados: " + e.getMessage());
            return;
        }
        BancoDados.Logado selecionado = tabelaLogados.getSelectionModel().getSelectedItem();
        tabelaLogados.setItems(FXCollections.observableArrayList(logados));
        if (selecionado != null) {
            logados.stream().filter(l -> l.token().equals(selecionado.token())).findFirst()
                    .ifPresent(l -> tabelaLogados.getSelectionModel().select(l));
        }
        long admins = logados.stream().filter(l -> "admin".equals(l.role())).count();
        resumoLogados.setText(logados.size() + " usuario(s) logado(s) - " + admins + " admin, "
                + (logados.size() - admins) + " comum");
    }

    private static TableColumn<InfoThread, String> coluna(String titulo, double largura,
                                                          Function<InfoThread, ObservableValue<String>> valor) {
        TableColumn<InfoThread, String> coluna = new TableColumn<>(titulo);
        coluna.setPrefWidth(largura);
        // Coluna nao encolhe abaixo da largura pensada para ela: em janela estreita a tabela ganha rolagem
        // horizontal em vez de cortar os titulos ("Thr", "Esta", "St")
        coluna.setMinWidth(largura);
        coluna.setCellValueFactory(c -> valor.apply(c.getValue()));
        return coluna;
    }

    private void mostrarThread(InfoThread info) {
        if (info == null) {
            painelThread.setTitulo("Conversa da thread selecionada");
            painelThread.usarLinhas(FXCollections.observableArrayList());
        } else {
            painelThread.setTitulo("Conversa de " + info.nome + " (" + info.remoto + ")");
            painelThread.usarLinhas(info.conversa);
        }
    }

    /** Aba que mostra a tabela usuarios do SQLite como ela esta gravada, relida pelo botao Atualizar. */
    private VBox abaBanco() {
        Label titulo = new Label("Tabela (" + ARQUIVO_BANCO + "):");
        titulo.getStyleClass().add("titulo-secao");
        seletorTabela.getSelectionModel().select("usuarios");
        seletorTabela.setOnAction(e -> atualizarBanco());
        resumoBanco.getStyleClass().add("contador");
        Button atualizar = new Button("Atualizar");
        atualizar.getStyleClass().add("botao-principal");
        atualizar.setOnAction(e -> atualizarBanco());
        // Deletar so vale para a tabela usuarios (apaga o usuario e encerra a sessao dele)
        Button deletar = new Button("Deletar usuario");
        deletar.getStyleClass().add("botao-perigo");
        deletar.disableProperty().bind(tabelaUsuarios.getSelectionModel().selectedItemProperty().isNull()
                .or(seletorTabela.valueProperty().isNotEqualTo("usuarios")));
        deletar.setOnAction(e -> deletarUsuario());

        Region espaco = new Region();
        HBox.setHgrow(espaco, Priority.ALWAYS);
        HBox cabecalho = new HBox(8, titulo, seletorTabela, espaco, resumoBanco, deletar, atualizar);
        cabecalho.setAlignment(Pos.CENTER_LEFT);

        tabelaUsuarios.setPlaceholder(new Label("Tabela vazia."));
        // Sem ajuste automatico: cada coluna tem a largura do seu conteudo e a tabela rola na horizontal
        tabelaUsuarios.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        VBox.setVgrow(tabelaUsuarios, Priority.ALWAYS);

        VBox painel = new VBox(6, cabecalho, tabelaUsuarios);
        painel.getStyleClass().add("painel-json");
        painel.setPadding(new Insets(8));

        // Listas de tokens das sessoes ativas (protocolo 3.14), relidas pelo mesmo botao Atualizar
        SplitPane listas = new SplitPane(
                painelSessoes(tituloAdmins, tabelaAdmins, "Nenhum administrador logado."),
                painelSessoes(tituloUsuarios, tabelaSessoesUsuarios, "Nenhum usuario comum logado."));

        SplitPane area = new SplitPane(painel, listas);
        area.setOrientation(Orientation.VERTICAL);
        area.setDividerPositions(0.6);
        VBox aba = new VBox(area);
        VBox.setVgrow(area, Priority.ALWAYS);
        aba.setPadding(new Insets(8));
        return aba;
    }

    private static VBox painelSessoes(Label titulo, TableView<BancoDados.Sessao> tabela, String vazia) {
        titulo.getStyleClass().add("titulo-secao");
        tabela.setPlaceholder(new Label(vazia));
        TableColumn<BancoDados.Sessao, String> user = new TableColumn<>("user");
        user.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().user()));
        user.setPrefWidth(110);
        TableColumn<BancoDados.Sessao, String> email = new TableColumn<>("email");
        email.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().email()));
        email.setPrefWidth(180);
        TableColumn<BancoDados.Sessao, String> token = new TableColumn<>("token");
        token.setCellValueFactory(c -> new SimpleStringProperty(c.getValue().token()));
        tabela.getColumns().addAll(List.of(user, email, token));
        // Colunas com largura propria: se a janela estreitar (meia tela), aparece a rolagem horizontal
        tabela.setColumnResizePolicy(TableView.UNCONSTRAINED_RESIZE_POLICY);
        VBox.setVgrow(tabela, Priority.ALWAYS);

        VBox painel = new VBox(6, titulo, tabela);
        painel.getStyleClass().add("painel-json");
        painel.setPadding(new Insets(8));
        return painel;
    }

    /** Le a tabela escolhida no banco e substitui as colunas e linhas exibidas pelo resultado da leitura. */
    private void atualizarBanco() {
        if (!abrirBanco()) {
            return;
        }
        BancoDados.Tabela tabela;
        List<BancoDados.Sessao> admins;
        List<BancoDados.Sessao> usuarios;
        try {
            tabela = banco.lerTabela(seletorTabela.getValue());
            admins = banco.sessoesAdmins();
            usuarios = banco.sessoesUsuarios();
        } catch (SQLException e) {
            erro("Banco de dados", "Nao foi possivel ler o banco: " + e.getMessage());
            return;
        }
        tabelaAdmins.setItems(FXCollections.observableArrayList(admins));
        tabelaSessoesUsuarios.setItems(FXCollections.observableArrayList(usuarios));
        tituloAdmins.setText("Whitelist de admin - tokens de administradores (" + admins.size() + ")");
        tituloUsuarios.setText("Tokens de usuarios comuns (" + usuarios.size() + ")");
        bancoLido = true;
        colunasBanco = tabela.colunas();

        tabelaUsuarios.getColumns().clear();
        for (int i = 0; i < tabela.colunas().size(); i++) {
            int indice = i;
            TableColumn<List<String>, String> coluna = new TableColumn<>(tabela.colunas().get(i));
            coluna.setCellValueFactory(c -> new SimpleStringProperty(exibir(c.getValue().get(indice))));
            int caracteres = coluna.getText().length();
            for (List<String> linha : tabela.linhas()) {
                caracteres = Math.max(caracteres, exibir(linha.get(indice)).length());
            }
            coluna.setPrefWidth(caracteres * 8 + 24);
            tabelaUsuarios.getColumns().add(coluna);
        }
        tabelaUsuarios.setItems(FXCollections.observableArrayList(tabela.linhas()));
        resumoBanco.setText(tabela.linhas().size() + " registro(s) - lido as " + LocalTime.now().format(HORA));
    }

    /** Pede confirmacao e apaga o usuario selecionado; depois rele o banco para a tabela refletir o resultado. */
    private void deletarUsuario() {
        List<String> linha = tabelaUsuarios.getSelectionModel().getSelectedItem();
        if (linha == null) {
            return;
        }
        long id = Long.parseLong(linha.get(colunasBanco.indexOf("id")));
        String descricao = "id " + id + " - " + linha.get(colunasBanco.indexOf("user"))
                + " (" + linha.get(colunasBanco.indexOf("email")) + ")";

        ButtonType confirmar = new ButtonType("Deletar", ButtonBar.ButtonData.OK_DONE);
        ButtonType cancelar = new ButtonType("Cancelar", ButtonBar.ButtonData.CANCEL_CLOSE);
        Alert alerta = new Alert(Alert.AlertType.WARNING,
                "Esta e uma operacao destrutiva: o usuario sera apagado do banco de dados e sua sessao, "
                        + "se houver, sera invalidada. Nao e possivel desfazer.\n\nTem certeza que deseja deletar\n"
                        + descricao + "?",
                confirmar, cancelar);
        alerta.setTitle("Confirmar exclusao");
        alerta.setHeaderText("Deletar usuario?");
        // Enter cancela: a exclusao so acontece clicando em Deletar
        ((Button) alerta.getDialogPane().lookupButton(confirmar)).setDefaultButton(false);
        ((Button) alerta.getDialogPane().lookupButton(cancelar)).setDefaultButton(true);
        if (alerta.showAndWait().orElse(cancelar) != confirmar) {
            return;
        }

        try {
            if (!banco.removerUsuario(id)) {
                erro("Exclusao recusada", "Nao e possivel deletar o ultimo administrador do sistema.");
                return;
            }
        } catch (SQLException e) {
            erro("Banco de dados", "Nao foi possivel deletar o usuario: " + e.getMessage());
            return;
        }
        System.out.println("Usuario " + descricao + " deletado pela interface do servidor.");
        painelGeral.evento("Servidor", "Usuario " + descricao + " deletado pela interface do servidor.");
        atualizarBanco();
    }

    private static String exibir(String valor) {
        return valor == null ? "NULL" : valor;
    }

    // ------------------------------------------------------------------ servidor

    /** Abre o banco se ainda nao estiver aberto. Retorna false (ja avisando o usuario) se falhar. */
    private boolean abrirBanco() {
        if (banco != null) {
            return true;
        }
        try {
            usarBanco(new BancoDados(ARQUIVO_BANCO));
            return true;
        } catch (SQLException e) {
            erro("Banco de dados", "Nao foi possivel abrir o banco " + ARQUIVO_BANCO + ": " + e.getMessage());
            return false;
        }
    }

    /** Liga a interface ao banco: a lista de usuarios logados passa a acompanhar cada mudanca de sessao. */
    void usarBanco(BancoDados novo) {
        banco = novo;
        banco.setOuvinteSessoes(this::agendarAtualizacaoLogados);
        atualizarLogados();
    }

    private void iniciarServidor() {
        int porta;
        try {
            porta = Integer.parseInt(campoPorta.getText().trim());
            if (porta < 1 || porta > 65535) {
                throw new NumberFormatException();
            }
        } catch (NumberFormatException e) {
            erro("Porta invalida", "Informe um numero entre 1 e 65535.");
            return;
        }

        if (!abrirBanco()) {
            return;
        }
        // O administrador padrao e garantido a cada inicio do servidor, inclusive depois de Parar
        try {
            banco.garantirAdminPadrao();
        } catch (SQLException e) {
            erro("Banco de dados", "Nao foi possivel garantir o administrador padrao: " + e.getMessage());
            return;
        }
        try {
            serverSocket = new ServerSocket(porta);
        } catch (BindException e) {
            erro("Porta ocupada", "A porta " + porta + " esta ocupada. Escolha outra porta.");
            return;
        } catch (IOException e) {
            erro("Erro ao abrir a porta", e.getMessage());
            return;
        }

        System.out.println("Servidor carregado na porta " + porta + ". Aguardando conexoes...\n");
        painelGeral.evento("Servidor", "Servidor carregado na porta " + porta + ". Aguardando conexoes...");
        ServerSocket socketAtual = serverSocket;
        Thread aceitador = new Thread(() -> {
            try {
                Servidor.atender(socketAtual, banco, new MonitorGui());
            } catch (IOException e) {
                // accept() interrompido pelo botao Parar
            }
        }, "Aceitador");
        aceitador.setDaemon(true);
        aceitador.start();

        campoPorta.setDisable(true);
        botaoIniciar.setDisable(true);
        botaoParar.setDisable(false);
        indicador.setText("Escutando na porta " + porta);
        indicador.getStyleClass().add("ativo");
    }

    private void pararServidor() {
        if (serverSocket == null) {
            return;
        }
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            // Ja fechado
        }
        serverSocket = null;
        for (InfoThread info : threads) {
            if (info.ativa) {
                info.tratador.encerrar();
            }
        }
        System.out.println("Servidor parado.");
        painelGeral.evento("Servidor", "Servidor parado.");

        campoPorta.setDisable(false);
        botaoIniciar.setDisable(false);
        botaoParar.setDisable(true);
        indicador.setText("Parado");
        indicador.getStyleClass().remove("ativo");
    }

    private void erro(String titulo, String texto) {
        Alert alerta = new Alert(Alert.AlertType.ERROR, texto);
        alerta.setHeaderText(titulo);
        alerta.showAndWait();
    }

    // ------------------------------------------------------------------ monitor

    /** Recebe os eventos das threads de atendimento e os repassa para a thread da interface. */
    private final class MonitorGui implements MonitorServidor {

        @Override
        public void conexaoAberta(TratadorCliente tratador) {
            Platform.runLater(() -> {
                InfoThread info = new InfoThread(tratador);
                threads.add(info);
                threadsAtivas.set(threadsAtivas.get() + 1);
                totalConexoes.set(totalConexoes.get() + 1);
                registrar(info, Linha.evento(info.nome, "Nova thread de comunicacao iniciada com cliente " + info.remoto));
                if (tabela.getSelectionModel().isEmpty()) {
                    tabela.getSelectionModel().select(info);
                }
            });
        }

        @Override
        public void mensagem(TratadorCliente tratador, Direcao direcao, String texto) {
            Platform.runLater(() -> {
                InfoThread info = buscar(tratador);
                if (info == null) {
                    return;
                }
                info.mensagens.set(info.mensagens.get() + 1);
                totalMensagens.set(totalMensagens.get() + 1);
                atualizarResumo(info, direcao, texto);
                registrar(info, Linha.mensagem(info.nome, direcao, texto));
            });
        }

        @Override
        public void conexaoEncerrada(TratadorCliente tratador, String motivo) {
            Platform.runLater(() -> {
                InfoThread info = buscar(tratador);
                if (info == null) {
                    return;
                }
                info.ativa = false;
                info.estado.set("Encerrada");
                threadsAtivas.set(threadsAtivas.get() - 1);
                registrar(info, Linha.evento(info.nome, "Conexao encerrada com " + info.remoto + " (" + motivo + ")"));
                tabela.refresh();
            });
        }

        private InfoThread buscar(TratadorCliente tratador) {
            for (InfoThread info : threads) {
                if (info.tratador == tratador) {
                    return info;
                }
            }
            return null;
        }

        /** Guarda a linha na conversa da thread e no painel geral. */
        private void registrar(InfoThread info, Linha linha) {
            PainelJson.adicionar(info.conversa, linha);
            painelGeral.adicionar(linha);
        }

        /** Atualiza as colunas "Ultima op", "Status" e "Usuario logado" a partir do JSON trafegado. */
        private void atualizarResumo(InfoThread info, Direcao direcao, String texto) {
            JsonObject json;
            try {
                json = Json.parseObjeto(texto);
            } catch (JsonParseException e) {
                if (direcao == Direcao.RECEBIDA) {
                    info.ultimaOp.set("(invalida)");
                }
                return;
            }
            String op = texto(json, "op");
            if (direcao == Direcao.RECEBIDA) {
                info.ultimaOp.set(op.isEmpty() ? "(sem op)" : op);
                info.ultimoStatus.set("...");
                if ("login".equals(op)) {
                    info.emailPendente = texto(json, "email");
                }
                return;
            }
            String status = texto(json, "status");
            info.ultimoStatus.set(status);
            boolean ok = "200".equals(status);
            switch (op) {
                case "login_response" -> {
                    if (ok) {
                        info.usuario.set(info.emailPendente + " (" + texto(json, "role") + ")");
                    }
                }
                case "logout_response", "delete_user_response" -> {
                    if (ok) {
                        info.usuario.set("-");
                    }
                }
                default -> {
                    if ("401".equals(status)) {
                        info.usuario.set("-");
                    }
                }
            }
        }

        private static String texto(JsonObject obj, String chave) {
            JsonElement valor = obj.get(chave);
            return valor != null && valor.isJsonPrimitive() ? valor.getAsString() : "";
        }
    }
}
