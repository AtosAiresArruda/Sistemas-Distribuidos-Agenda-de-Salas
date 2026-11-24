package br.edu.utfpr.sd.servidor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

/**
 * Versao final, item h: a interface do servidor mostra a lista de usuarios logados sempre atualizada (login,
 * logout e queda de conexao aparecem sem clicar em nada). Abre a janela do servidor:
 * mvn test -Dgui=true -Dtest=ServidorGuiTest
 */
@EnabledIfSystemProperty(named = "gui", matches = "true")
class ServidorGuiTest {

    @TempDir
    Path pasta;

    private ServidorApp app;
    private Stage palco;

    @BeforeAll
    static void iniciarJavaFx() {
        try {
            Platform.startup(() -> {
            });
        } catch (IllegalStateException jaIniciado) {
            // Outro teste ja iniciou o JavaFX
        }
        Platform.setImplicitExit(false);
    }

    @BeforeEach
    void abrirServidor() throws Exception {
        app = new ServidorApp();
        BancoDados banco = new BancoDados(pasta.resolve("teste.db").toString());
        banco.cadastrar("joao", "joao@email.com", "senha123");
        int porta;
        try (ServerSocket livre = new ServerSocket(0)) {
            porta = livre.getLocalPort();
        }
        fx(() -> {
            palco = new Stage();
            app.start(palco);
            app.usarBanco(banco);
            this.<TextField>campo("campoPorta").setText(String.valueOf(porta));
            invocar("iniciarServidor");
            return null;
        });
        this.porta = porta;
    }

    private int porta;

    @AfterEach
    void fecharServidor() throws Exception {
        fx(() -> {
            app.stop();
            palco.close();
            return null;
        });
        Thread.sleep(300);
    }

    @Test
    void itemH_listaDeUsuariosLogadosSempreAtualizada() throws Exception {
        assertEquals(List.of(), logados());

        ServidorDeTeste.Cliente joao = conectar();
        ServidorDeTeste.Cliente admin = conectar();
        String tokenJoao = joao.logar("joao@email.com", "senha123");
        admin.logarAdmin();
        esperarLogados(List.of("admin (admin)", "joao (user)"));
        assertTrue(fx(() -> this.<Label>campo("resumoLogados").getText()).startsWith("2 usuario(s) logado(s)"));

        // Logout: sai da lista na hora
        joao.comToken("logout", tokenJoao);
        esperarLogados(List.of("admin (admin)"));

        // Queda da conexao conta como logout (decisao do projeto): tambem sai da lista
        admin.close();
        esperarLogados(List.of());
        joao.close();
    }

    private ServidorDeTeste.Cliente conectar() throws Exception {
        return new ServidorDeTeste.Cliente(new br.edu.utfpr.sd.comum.ConexaoJson(
                new java.net.Socket("127.0.0.1", porta), "Teste"));
    }

    private List<String> logados() throws Exception {
        return fx(() -> this.<TableView<BancoDados.Logado>>campo("tabelaLogados").getItems().stream()
                .map(l -> l.user() + " (" + l.role() + ")").toList());
    }

    /** Espera a tabela mudar sozinha (sem clicar em Atualizar), bem antes do relogio de 5 s. */
    private void esperarLogados(List<String> esperado) throws Exception {
        long limite = System.currentTimeMillis() + 2000;
        while (!logados().equals(esperado)) {
            assertTrue(System.currentTimeMillis() < limite, "esperado " + esperado + ", na tela " + logados());
            Thread.sleep(50);
        }
    }

    private void invocar(String metodo) {
        try {
            Method m = ServidorApp.class.getDeclaredMethod(metodo);
            m.setAccessible(true);
            m.invoke(app);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T campo(String nome) {
        try {
            Field f = ServidorApp.class.getDeclaredField(nome);
            f.setAccessible(true);
            return (T) f.get(app);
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
        return resultado.get(10, TimeUnit.SECONDS);
    }
}
