package br.edu.utfpr.sd.servidor;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tokens das sessoes ativas, separados em duas listas: usuarios comuns e administradores.
 * Um token ativo esta em exatamente uma das listas. Todo token e validado por elas, e so a
 * lista de admin (whitelist, protocolo 3.14) libera as operacoes de administrador.
 * As alteracoes sao feitas pelo BancoDados, junto com a gravacao no banco.
 */
public class ListasTokens {

    private final Set<String> usuarios = ConcurrentHashMap.newKeySet();
    private final Set<String> admins = ConcurrentHashMap.newKeySet();
    // Avisado a cada mudanca nas listas (painel "Usuarios logados" da interface do servidor)
    private volatile Runnable ouvinte = () -> {
    };

    public void setOuvinte(Runnable ouvinte) {
        this.ouvinte = ouvinte == null ? () -> {
        } : ouvinte;
    }

    /** Coloca o token na lista do perfil ("admin" ou "user"). */
    public void adicionar(String token, String role) {
        usuarios.remove(token);
        admins.remove(token);
        ("admin".equals(role) ? admins : usuarios).add(token);
        ouvinte.run();
    }

    public void remover(String token) {
        boolean mudou = usuarios.remove(token) | admins.remove(token);
        if (mudou) {
            ouvinte.run();
        }
    }

    /** Todos os tokens ativos, das duas listas. */
    public List<String> todos() {
        List<String> todos = new java.util.ArrayList<>(usuarios);
        todos.addAll(admins);
        return todos;
    }

    /** Promocao ou rebaixamento: o token passa para a lista do novo perfil, se estiver ativo. */
    public void mover(String token, String role) {
        if (ativo(token)) {
            adicionar(token, role);
        }
    }

    public boolean ativo(String token) {
        return usuarios.contains(token) || admins.contains(token);
    }

    public boolean ehAdmin(String token) {
        return admins.contains(token);
    }

    public List<String> tokensUsuarios() {
        return List.copyOf(usuarios);
    }

    public List<String> tokensAdmins() {
        return List.copyOf(admins);
    }
}
