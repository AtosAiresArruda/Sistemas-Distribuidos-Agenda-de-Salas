package br.edu.utfpr.sd;

import br.edu.utfpr.sd.cliente.ClienteApp;
import br.edu.utfpr.sd.comum.ConexaoJson;
import br.edu.utfpr.sd.comum.Json;
import br.edu.utfpr.sd.gui.PainelJson;
import br.edu.utfpr.sd.servidor.BancoDados;
import br.edu.utfpr.sd.servidor.ServidorApp;
import com.google.gson.JsonObject;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.beans.property.BooleanProperty;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextInputControl;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;
import javax.imageio.ImageIO;

/**
 * Demonstracao visual da EP-3 (versao final, protocolo 2.11): abre as janelas reais do Servidor e do Cliente lado a
 * lado e executa, com pausas, o fluxo principal do usuario comum (itens b-f / h, j-m) e o fluxo secundario (erros
 * do cliente, role falsificado, JSON fora do formato, varios logins, reservas simultaneas e conexao cortada).
 * Cada passo confere o retorno mostrado na tela e grava uma captura das duas janelas.
 *
 * <p>Uso (na pasta a2666170, depois de {@code mvn test-compile}): o banco "agenda.db" e criado na pasta de trabalho,
 * entao rode a partir de uma pasta vazia. Argumentos: [porta] [pasta das capturas] [pausa em ms].
 */
public final class DemoEp3 {

    private static final String DIA = "2099-03-02";        // segunda-feira (dia 2)
    private static final String OUTRO_DIA = "2099-03-09";  // segunda seguinte
    private static final String TERCA = "2099-03-03";

    private final int porta;
    private final Path capturas;
    private final long pausa;
    private ServidorApp servidor;
    private ClienteApp cliente;
    private Stage palcoServidor;
    private Stage palcoCliente;
    private int passo;
    private final List<String> falhas = new ArrayList<>();

    private DemoEp3(int porta, Path capturas, long pausa) {
        this.porta = porta;
        this.capturas = capturas;
        this.pausa = pausa;
    }

    public static void main(String[] args) throws Exception {
        int porta = args.length > 0 ? Integer.parseInt(args[0]) : 23457;
        Path capturas = Path.of(args.length > 1 ? args[1] : "capturas");
        long pausa = args.length > 2 ? Long.parseLong(args[2]) : 1500;
        Files.createDirectories(capturas);
        Platform.startup(() -> {
        });
        Platform.setImplicitExit(false);
        DemoEp3 demo = new DemoEp3(porta, capturas, pausa);
        try {
            demo.executar();
        } catch (Throwable t) {
            t.printStackTrace();
            demo.falhas.add("Excecao: " + t);
        }
        System.out.println();
        System.out.println(demo.falhas.isEmpty() ? "DEMO: todos os passos conferidos na tela."
                : "DEMO: " + demo.falhas.size() + " passo(s) com retorno diferente do esperado:");
        demo.falhas.forEach(f -> System.out.println("  - " + f));
        boolean manterAberto = args.length > 3 && "manter".equals(args[3]);
        if (manterAberto) {
            Platform.setImplicitExit(true);
            long limite = System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(10);
            while (System.currentTimeMillis() < limite && demo.algumaJanelaAberta()) {
                Thread.sleep(500);
            }
        }
        System.exit(demo.falhas.isEmpty() ? 0 : 1);
    }

    private boolean algumaJanelaAberta() throws Exception {
        return fx(() -> palcoServidor.isShowing() || palcoCliente.isShowing());
    }

    private void executar() throws Exception {
        abrirJanelas();

        titulo("Servidor: informa a porta e inicia");
        fx(() -> {
            ((TextInputControl) campo(servidor, "campoPorta")).setText(String.valueOf(porta));
            invocar(servidor, "iniciarServidor");
            return null;
        });
        captura("servidor-iniciado");

        // ---------------------------------------------------------------- preparacao
        titulo("Preparacao: o admin (outra conexao) cadastra 3 salas; joao e maria se cadastram");
        try (Outro admin = new Outro()) {
            String t = admin.logar("admin@admin.com", "admin");
            admin.enviar("{\"op\":\"create_room\",\"token\":\"" + t + "\",\"name\":\"Sala B12\",\"capacity\":\"10\","
                    + "\"location\":\"Bloco B - 1 andar\",\"resources\":[\"projetor\"],\"slots\":[\"2M1\",\"2M2\","
                    + "\"2M3\",\"2M4\",\"2M5\",\"2M6\",\"2T1\",\"2T2\",\"2T3\"]}");
            admin.enviar("{\"op\":\"create_room\",\"token\":\"" + t + "\",\"name\":\"Lab B204\",\"capacity\":\"4\","
                    + "\"location\":\"Bloco B - 2 andar\",\"resources\":[],\"slots\":[\"2M1\",\"2M2\",\"2M3\",\"2M4\","
                    + "\"2M5\",\"2M6\",\"2T1\",\"2T2\",\"2T3\"]}");
            admin.enviar("{\"op\":\"create_room\",\"token\":\"" + t + "\",\"name\":\"Auditorio\",\"capacity\":\"50\","
                    + "\"location\":\"Bloco A\",\"resources\":[\"som\"],\"slots\":[\"3M1\",\"3M2\",\"3M3\"]}");
            admin.enviar("{\"op\":\"logout\",\"token\":\"" + t + "\"}");
        }
        texto("campoIp", "127.0.0.1");
        texto("campoPorta", String.valueOf(porta));
        cadastrar("joao", "joao@email.com", "senha123");
        cadastrar("maria", "maria@email.com", "senha123");

        // ---------------------------------------------------------------- fluxo principal
        titulo("h) Login do joao pela interface; maria entra por outra conexao: o servidor lista os dois");
        texto("loginEmail", "joao@email.com");
        texto("loginSenha", "senha123");
        acionar("login", "retornoConta", "info");
        Outro maria = new Outro();
        String tokenMaria = maria.logar("maria@email.com", "senha123");
        aba("abaReservas");
        esperarLogados(2);
        captura("h-logados-joao-e-maria");

        titulo("b/j) list_rooms com data, periodo e capacidade minima: quais salas estao livres");
        texto("resFiltroData", DIA);
        escolher("resFiltroInicio", "13:00");
        escolher("resFiltroFim", "14:40");
        texto("resFiltroCapacidade", "6");
        acionar("resListRooms", "retornoReservas", "200 - Consulta realizada com sucesso");
        captura("b-list-rooms-livres");

        titulo("b/j) read_room sem room_id (v2.11): o dia inteiro de todas as salas");
        texto("resData", DIA);
        acionar("resVerDiaTodas", "retornoReservas", "200 - Consulta realizada com sucesso");
        captura("b-dia-de-todas-as-salas");

        titulo("b/j) read_room da sala 1 (horarios vagos) e check_availability do periodo");
        texto("resSala", "1");
        acionar("resVerAgenda", "retornoReservas", "200 - Consulta realizada com sucesso");
        escolher("resInicio", "13:00");
        escolher("resFim", "14:40");
        acionar("checkAvailability", "retornoReservas", "200 - Consulta realizada com sucesso");
        rolarAte("resDisponivel");
        captura("b-agenda-e-disponibilidade");

        titulo("d/l) create_reservation: sala 1, dia, 13:00-14:40, topico e 6 participantes");
        texto("resTopico", "Reuniao de projeto");
        texto("resParticipantes", "6");
        acionar("createReservation", "retornoReservas", "201 - Reserva realizada com sucesso");
        rolarAte("resTabelaAgenda");
        captura("d-reserva-criada");

        titulo("c/k) list_reservations (mine) e read_reservation pelo ID");
        acionar("resListReservations", "retornoReservas", "200 - Consulta realizada com sucesso");
        acionar("readReservation", "retornoReservas", "200 - Consulta realizada com sucesso");
        rolarAte("resLidaHorario");
        captura("c-minhas-reservas-e-por-id");

        titulo("e/m) update_reservation para a sala 2 (capacidade 4) com 6 participantes -> 400 com explicacao");
        texto("resNovaSala", "2");
        acionar("updateReservation", "retornoReservas", "400 - Dados da reserva em formato invalido\nConfira:");
        rolarAte("resNovaSala");
        captura("e-troca-sala-capacidade-400");

        titulo("e/m) update_reservation: troca sala, dia, horario, topico e participantes numa requisicao (v2.10)");
        texto("resNovaData", OUTRO_DIA);
        escolher("resNovoInicio", "07:30");
        escolher("resNovoFim", "09:10");
        texto("resNovoTopico", "Revisao do projeto");
        texto("resNovosParticipantes", "4");
        acionar("updateReservation", "retornoReservas", "200 - Reserva atualizada com sucesso");
        acionar("readReservation", "retornoReservas", "200 - Consulta realizada com sucesso");
        rolarAte("resLidaHorario");
        captura("e-troca-sala-e-dia");

        titulo("e/m) UC libera a sala: encurta o fim para 08:20 (o resto do horario fica livre)");
        escolher("resNovoFim", "08:20");
        acionar("updateReservation", "retornoReservas", "200 - Reserva atualizada com sucesso");
        texto("resSala", "2");
        texto("resData", OUTRO_DIA);
        acionar("resVerAgenda", "retornoReservas", "200 - Consulta realizada com sucesso");
        rolarAte("resTabelaAgenda");
        captura("e-libera-a-sala");

        titulo("f) delete_reservation: cancela a reserva ativa");
        acionarComConfirmacao("deleteReservation", "retornoReservas", "200 - Reserva cancelada com sucesso");
        rolarAte("resTabelaMinhas");
        captura("f-cancela-reserva");

        // ---------------------------------------------------------------- fluxo secundario
        titulo("5) Reserva duplicada: maria reserva 07:30-09:10 na sala 1; joao tenta o mesmo horario -> 409");
        JsonObject rMaria = maria.enviar("{\"op\":\"create_reservation\",\"token\":\"" + tokenMaria + "\","
                + "\"room_id\":\"1\",\"date\":\"" + DIA + "\",\"start_time\":\"07:30\",\"end_time\":\"09:10\","
                + "\"topic\":\"Aula da maria\",\"participants\":\"3\"}");
        String reservaMaria = rMaria.get("reservation_id").getAsString();
        texto("resSala", "1");
        texto("resData", DIA);
        escolher("resInicio", "07:30");
        escolher("resFim", "09:10");
        texto("resTopico", "Tentativa");
        texto("resParticipantes", "2");
        acionar("createReservation", "retornoReservas", "409 - Sala ja reservada no periodo solicitado\nOutra");
        rolarAte("resTabelaAgenda");
        captura("sec-reserva-duplicada-409");

        titulo("i) 8 clientes reservam a sala 1, 13:00-14:40, ao mesmo tempo: so um consegue");
        int[] placar = corridaDeReservas(8);
        conferirValor("corrida", placar[0] + " x 201, " + placar[1] + " x 409", "1 x 201, 7 x 409");
        acionar("resVerAgenda", "retornoReservas", "200 - Consulta realizada com sucesso");
        rolarAte("resTabelaAgenda");
        captura("i-corrida-um-201-resto-409");

        titulo("Erros de regra: data passada, participantes > capacidade, fora do funcionamento");
        texto("resData", "2020-03-02");
        escolher("resInicio", "13:00");
        escolher("resFim", "13:50");
        acionar("createReservation", "retornoReservas", "Inicio no passado");
        captura("sec-data-passada-aviso-local");
        jsonManual("{\"op\":\"create_reservation\",\"token\":\"" + token() + "\",\"room_id\":\"1\",\"date\":\"2020-03-02\","
                + "\"start_time\":\"13:00\",\"end_time\":\"13:50\",\"topic\":\"Aula\",\"participants\":\"2\"}",
                "400", "Dados da reserva em formato invalido");
        texto("resData", DIA);
        texto("resParticipantes", "11");
        acionar("createReservation", "retornoReservas", "400 - Dados da reserva em formato invalido");
        texto("resParticipantes", "2");
        escolher("resInicio", "15:50");
        escolher("resFim", "16:40");
        acionar("createReservation", "retornoReservas", "409 - Horario fora do funcionamento da sala\nA sala");
        captura("sec-fora-do-funcionamento-409");
        texto("resSala", "3");
        texto("resData", TERCA);
        escolher("resInicio", "07:30");
        escolher("resFim", "08:20");
        acionar("createReservation", "retornoReservas", "201 - Reserva realizada com sucesso");

        titulo("Erros locais: o cliente avisa antes de enviar (nada vai ao servidor)");
        texto("resSala", "1");
        texto("resData", "2099-02-30");
        acionar("createReservation", "retornoReservas", "Data invalida");
        texto("resData", DIA);
        escolher("resInicio", "09:10");
        escolher("resFim", "08:20");
        acionar("createReservation", "retornoReservas", "Periodo invalido");
        captura("sec-validacao-local");

        titulo("Reserva de outro usuario: joao tenta ler, alterar e cancelar a reserva da maria -> 403");
        texto("resReservaId", reservaMaria);
        acionar("readReservation", "retornoReservas", "403 - Permissao insuficiente\nVoce");
        texto("resNovoTopico", "Roubo");
        acionar("updateReservation", "retornoReservas", "403 - Permissao insuficiente");
        acionarComConfirmacao("deleteReservation", "retornoReservas", "403 - Permissao insuficiente");
        captura("sec-reserva-de-terceiro-403");

        titulo("1) JSON com \"role\":\"admin\" e token de usuario comum -> 403 (o role nunca vem do cliente)");
        jsonManual("{\"op\":\"list_reservations\",\"token\":\"" + token() + "\",\"scope\":\"all\",\"role\":\"admin\"}",
                "403", "Permissao insuficiente");
        jsonManual("{\"op\":\"delete_reservation\",\"token\":\"" + token() + "\",\"reservation_id\":\"" + reservaMaria
                + "\",\"role\":\"admin\"}", "403", "Permissao insuficiente");
        jsonManual("{\"op\":\"update_reservation\",\"token\":\"" + token() + "\",\"reservation_id\":\"" + reservaMaria
                + "\",\"room_id\":\"2\",\"start_time\":\"\",\"end_time\":\"\",\"topic\":\"\",\"participants\":\"\","
                + "\"role\":\"admin\"}", "403", "Permissao insuficiente");
        jsonManual("{\"op\":\"create_room\",\"token\":\"" + token() + "\",\"role\":\"admin\",\"name\":\"Sala X\","
                + "\"capacity\":\"5\",\"location\":\"B\",\"resources\":[],\"slots\":[\"2M1\"]}", "403",
                "Permissao insuficiente");
        captura("sec-role-admin-falso-403");

        titulo("2) JSON fora do formato do protocolo");
        jsonManual("{\"op\":\"create_reservation\",\"token\":", "400", "Requisicao invalida");
        jsonManual("[\"create_reservation\"]", "400", "Requisicao invalida");
        jsonManual("{\"op\":\"reservar_sala\"}", "400", "Operacao desconhecida");
        jsonManual("{\"op\":\"create_reservation\",\"token\":\"" + token() + "\",\"room_id\":1,\"date\":\"" + DIA
                + "\",\"start_time\":\"13:00\",\"end_time\":\"13:50\",\"topic\":\"Aula\",\"participants\":\"2\"}",
                "400", "Dados da reserva em formato invalido");
        jsonManual("{\"op\":\"update_reservation\",\"token\":\"" + token() + "\",\"reservation_id\":\"1\",\"start_time\":\"\","
                + "\"end_time\":\"\",\"topic\":\"\",\"participants\":\"\"}", "400", "Nenhum dado para atualizar");
        jsonManual("{\"op\":\"read_room\",\"token\":\"" + token() + "\",\"room_id\":\"\"}", "400",
                "Dados em formato invalido");
        // Depois de tudo isso a conexao e a sessao continuam valendo (regra 1.12)
        jsonManual("{\"op\":\"read_user\",\"token\":\"" + token() + "\"}", "200", "Consulta realizada com sucesso");
        captura("sec-json-fora-do-formato");

        titulo("4) Varios logins na mesma conta: com a sessao do joao ativa, outro login -> 409");
        try (Outro intruso = new Outro()) {
            JsonObject r = intruso.enviar("{\"op\":\"login\",\"email\":\"joao@email.com\",\"password\":\"senha123\"}");
            conferirValor("login repetido", r.get("status").getAsString() + " " + r.get("message").getAsString(),
                    "409 Usuario ja possui sessao ativa");
        }
        captura("sec-login-repetido-409");

        titulo("3) Conexao cortada: maria cai sem logout; o servidor tira a maria da lista e ela pode logar de novo");
        esperarLogados(2);
        maria.cortar();
        esperarLogados(1);
        captura("sec-conexao-cortada");
        try (Outro volta = new Outro()) {
            JsonObject r = volta.enviar("{\"op\":\"login\",\"email\":\"maria@email.com\",\"password\":\"senha123\"}");
            conferirValor("login depois da queda", r.get("status").getAsString(), "200");
            esperarLogados(2);
            captura("sec-maria-loga-de-novo");
        }

        titulo("Fim: logout do joao; as duas janelas mostram o estado final");
        aba("abaConta");
        acionar("logout", "retornoLogin", "info");
        esperarLogados(0);
        captura("fim");
    }

    // ------------------------------------------------------------------ concorrencia

    /** n clientes (conexoes novas) disputam a sala 1, 13:00-14:40; devolve {201, 409}. */
    private int[] corridaDeReservas(int n) throws Exception {
        List<Outro> outros = new ArrayList<>();
        List<String> tokens = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Outro o = new Outro();
            String user = "corrida" + (char) ('a' + i);
            o.enviar("{\"op\":\"register\",\"email\":\"" + user + "@email.com\",\"user\":\"" + user
                    + "\",\"password\":\"senha123\"}");
            tokens.add(o.logar(user + "@email.com", "senha123"));
            outros.add(o);
        }
        esperarLogados(1 + 1 + n);
        captura("i-corrida-clientes-logados");
        CountDownLatch largada = new CountDownLatch(1);
        ExecutorService threads = Executors.newFixedThreadPool(n);
        List<Future<JsonObject>> respostas = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            Outro o = outros.get(i);
            String linha = "{\"op\":\"create_reservation\",\"token\":\"" + tokens.get(i) + "\",\"room_id\":\"1\","
                    + "\"date\":\"" + DIA + "\",\"start_time\":\"13:00\",\"end_time\":\"14:40\",\"topic\":\"Corrida\","
                    + "\"participants\":\"2\"}";
            respostas.add(threads.submit(() -> {
                largada.await();
                return o.enviar(linha);
            }));
        }
        largada.countDown();
        int[] placar = new int[2];
        for (Future<JsonObject> f : respostas) {
            String status = f.get(20, TimeUnit.SECONDS).get("status").getAsString();
            placar["201".equals(status) ? 0 : 1]++;
        }
        threads.shutdown();
        for (Outro o : outros) {
            o.enviar("{\"op\":\"logout\",\"token\":\"" + tokens.get(outros.indexOf(o)) + "\"}");
            o.close();
        }
        return placar;
    }

    /** Outra conexao TCP (outro cliente da turma), sem interface. */
    private final class Outro implements AutoCloseable {
        private final Socket socket;
        private final ConexaoJson conexao;

        Outro() throws IOException {
            socket = new Socket("127.0.0.1", porta);
            conexao = new ConexaoJson(socket, "Outro cliente", false);
        }

        JsonObject enviar(String linha) throws IOException {
            conexao.enviarTexto(linha);
            return Json.parseObjeto(conexao.receber());
        }

        String logar(String email, String senha) throws IOException {
            return enviar("{\"op\":\"login\",\"email\":\"" + email + "\",\"password\":\"" + senha + "\"}")
                    .get("token").getAsString();
        }

        /** Queda abrupta: manda meia requisicao e fecha com RST, sem logout. */
        void cortar() throws IOException {
            socket.getOutputStream().write("{\"op\":\"create_reservation\",\"tok".getBytes(StandardCharsets.UTF_8));
            socket.getOutputStream().flush();
            socket.setSoLinger(true, 0);
            socket.close();
        }

        @Override
        public void close() throws IOException {
            conexao.close();
        }
    }

    private void esperarLogados(int quantos) throws Exception {
        long limite = System.currentTimeMillis() + 8000;
        while (logados() != quantos && System.currentTimeMillis() < limite) {
            Thread.sleep(100);
        }
        conferirValor("usuarios logados no servidor", String.valueOf(logados()), String.valueOf(quantos));
        pausar();
    }

    @SuppressWarnings("unchecked")
    private int logados() throws Exception {
        return fx(() -> ((TableView<BancoDados.Logado>) campo(servidor, "tabelaLogados")).getItems().size());
    }

    // ------------------------------------------------------------------ janelas

    private void abrirJanelas() throws Exception {
        fx(() -> {
            Rectangle2D tela = Screen.getPrimary().getVisualBounds();
            double metade = Math.max(900, tela.getWidth() / 2);
            servidor = new ServidorApp();
            palcoServidor = new Stage();
            servidor.start(palcoServidor);
            palcoServidor.setX(tela.getMinX());
            palcoServidor.setY(tela.getMinY());
            palcoServidor.setWidth(metade);
            palcoServidor.setHeight(tela.getHeight());
            cliente = new ClienteApp();
            palcoCliente = new Stage();
            cliente.start(palcoCliente);
            palcoCliente.setX(tela.getMaxX() - metade);
            palcoCliente.setY(tela.getMinY());
            palcoCliente.setWidth(metade);
            palcoCliente.setHeight(tela.getHeight());
            return null;
        });
        Thread.sleep(pausa);
    }

    private void titulo(String texto) {
        System.out.println();
        System.out.println("==== " + texto);
    }

    private void cadastrar(String user, String email, String senha) throws Exception {
        texto("cadastroEmail", email);
        texto("cadastroUsuario", user);
        texto("cadastroSenha", senha);
        acionar("register", "retornoLogin", "201 - Usuario cadastrado com sucesso");
    }

    private void aba(String nome) throws Exception {
        fx(() -> {
            ((TabPane) campo(cliente, "abas")).getSelectionModel().select((Tab) campo(cliente, nome));
            return null;
        });
        pausar();
    }

    private void texto(String nome, String valor) throws Exception {
        fx(() -> {
            ((TextInputControl) campo(cliente, nome)).setText(valor);
            return null;
        });
    }

    private void escolher(String nome, String valor) throws Exception {
        fx(() -> {
            ((ComboBox<?>) campo(cliente, nome)).getSelectionModel().select(
                    ((ComboBox<?>) campo(cliente, nome)).getItems().indexOf(valor));
            return null;
        });
    }

    /** Rola a aba Reservas ate o componente, como o usuario faria para ver o resultado. */
    private void rolarAte(String nome) throws Exception {
        fx(() -> {
            javafx.scene.Node alvo = (javafx.scene.Node) campo(cliente, nome);
            javafx.scene.Node p = alvo;
            while (p != null && !(p instanceof ScrollPane)) {
                p = p.getParent();
            }
            if (p instanceof ScrollPane rolagem) {
                double altura = rolagem.getContent().getBoundsInLocal().getHeight()
                        - rolagem.getViewportBounds().getHeight();
                double y = rolagem.getContent().sceneToLocal(alvo.localToScene(0, 0)).getY();
                rolagem.setVvalue(altura <= 0 ? 0 : Math.min(1, Math.max(0, (y - 40) / altura)));
            }
            return null;
        });
        Thread.sleep(300);
    }

    /** Executa uma operacao do cliente e confere o retorno mostrado (prefixo; "info" so confere que nao e erro). */
    private void acionar(String metodo, String retorno, String esperado) throws Exception {
        fx(() -> {
            invocar(cliente, metodo);
            return null;
        });
        esperarRede();
        conferir(metodo, retorno, esperado);
        pausar();
    }

    private void acionarComConfirmacao(String metodo, String retorno, String esperado) throws Exception {
        Platform.runLater(() -> invocar(cliente, metodo));
        long limite = System.currentTimeMillis() + 10_000;
        while (fx(DemoEp3::dialogo) == null) {
            if (System.currentTimeMillis() > limite) {
                throw new IllegalStateException("janela de confirmacao nao apareceu");
            }
            Thread.sleep(50);
        }
        Thread.sleep(pausa / 2);
        fx(() -> {
            ((Button) dialogo().lookupButton(ButtonType.OK)).fire();
            return null;
        });
        esperarRede();
        conferir(metodo, retorno, esperado);
        pausar();
    }

    private void conferir(String metodo, String retorno, String esperado) throws Exception {
        String mostrado = fx(() -> ((Label) campo(cliente, retorno)).getText());
        boolean ok = "info".equals(esperado) ? !mostrado.matches("^[45]\\d\\d.*") : mostrado.startsWith(esperado);
        System.out.println((ok ? "  OK     " : "  FALHOU ") + metodo + " -> " + mostrado.replace("\n", " | "));
        if (!ok) {
            falhas.add(metodo + ": esperado '" + esperado + "', tela mostrou '" + mostrado + "'");
        }
    }

    private void conferirValor(String oQue, String obtido, String esperado) {
        boolean ok = obtido.equals(esperado);
        System.out.println((ok ? "  OK     " : "  FALHOU ") + oQue + " -> " + obtido);
        if (!ok) {
            falhas.add(oQue + ": esperado '" + esperado + "', obtido '" + obtido + "'");
        }
    }

    /** Envia a linha pelo campo "JSON manual" do cliente e confere status e message da resposta recebida. */
    private void jsonManual(String linha, String status, String message) throws Exception {
        texto("campoJsonManual", linha);
        pausar();
        int antes = fx(() -> recebidas().size());
        fx(() -> {
            invocar(cliente, "jsonManual");
            return null;
        });
        esperarRede();
        String resposta = fx(() -> {
            List<PainelJson.Linha> linhas = recebidas();
            return linhas.size() > antes ? linhas.get(linhas.size() - 1).texto() : "(sem resposta)";
        });
        boolean ok = resposta.contains("\"status\":\"" + status + "\"")
                && resposta.contains("\"message\":\"" + message + "\"");
        System.out.println((ok ? "  OK     " : "  FALHOU ") + linha + "\n           <- " + resposta);
        if (!ok) {
            falhas.add(linha + ": esperado " + status + " '" + message + "', recebeu " + resposta);
        }
        pausar();
    }

    @SuppressWarnings("unchecked")
    private List<PainelJson.Linha> recebidas() {
        PainelJson painel = (PainelJson) campo(cliente, "painelJson");
        ListView<PainelJson.Linha> lista = (ListView<PainelJson.Linha>) campo(painel, "lista");
        return lista.getItems().stream().filter(l -> l.direcao() == ConexaoJson.Direcao.RECEBIDA).toList();
    }

    private String token() throws Exception {
        return fx(() -> (String) campo(cliente, "token"));
    }

    private void esperarRede() throws Exception {
        int livre = 0;
        long limite = System.currentTimeMillis() + 15_000;
        while (livre < 4 && System.currentTimeMillis() < limite) {
            Thread.sleep(50);
            boolean ocupado = fx(() -> ((BooleanProperty) campo(cliente, "ocupado")).get());
            livre = ocupado ? 0 : livre + 1;
        }
    }

    private void pausar() throws InterruptedException {
        Thread.sleep(pausa);
    }

    /** Grava a imagem das duas janelas (snapshot do JavaFX), uma ao lado da outra. */
    private void captura(String nome) throws Exception {
        String arquivo = String.format("%02d-%s", ++passo, nome);
        for (String lado : new String[] {"servidor", "cliente"}) {
            WritableImage imagem = fx(() -> ("servidor".equals(lado) ? palcoServidor : palcoCliente).getScene()
                    .snapshot(null));
            gravarPng(imagem, capturas.resolve(arquivo + "-" + lado + ".png").toFile());
        }
    }

    private static void gravarPng(WritableImage imagem, File destino) throws Exception {
        int w = (int) imagem.getWidth();
        int h = (int) imagem.getHeight();
        java.awt.image.BufferedImage saida = new java.awt.image.BufferedImage(w, h,
                java.awt.image.BufferedImage.TYPE_INT_ARGB);
        PixelReader leitor = imagem.getPixelReader();
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                saida.setRGB(x, y, leitor.getArgb(x, y));
            }
        }
        ImageIO.write(saida, "png", destino);
    }

    // ------------------------------------------------------------------ reflexao e thread do JavaFX

    private static DialogPane dialogo() {
        for (Window janela : Window.getWindows()) {
            if (janela.isShowing() && janela.getScene() != null
                    && janela.getScene().getRoot() instanceof DialogPane d) {
                return d;
            }
        }
        return null;
    }

    private static void invocar(Object alvo, String metodo) {
        try {
            Method m = alvo.getClass().getDeclaredMethod(metodo);
            m.setAccessible(true);
            m.invoke(alvo);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object campo(Object alvo, String nome) {
        try {
            Field f = alvo.getClass().getDeclaredField(nome);
            f.setAccessible(true);
            return f.get(alvo);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T fx(Callable<T> acao) throws Exception {
        CompletableFuture<T> resultado = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                resultado.complete(acao.call());
            } catch (Throwable t) {
                resultado.completeExceptionally(t);
            }
        });
        return resultado.get(20, TimeUnit.SECONDS);
    }
}
