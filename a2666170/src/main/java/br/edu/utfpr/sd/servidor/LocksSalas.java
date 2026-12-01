package br.edu.utfpr.sd.servidor;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Um lock por sala (room_id), protocolo 5.1 e 5.5: verificar a disponibilidade e gravar a reserva acontecem na
 * mesma secao critica. Com dois clientes reservando a mesma sala ao mesmo tempo, o primeiro a obter o lock recebe
 * 201 e o segundo ja encontra a reserva gravada (409). Salas diferentes nao esperam uma pela outra.
 * update_room e delete_room usam o mesmo lock, para nenhuma reserva nova entrar no meio da checagem deles.
 */
public final class LocksSalas {

    private static final ConcurrentHashMap<Long, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

    private LocksSalas() {
    }

    /** Trecho executado com o lock da sala. */
    @FunctionalInterface
    public interface Trecho<T> {
        T executar() throws Exception;
    }

    /** Executa o trecho com o lock da sala; outras threads que pedirem a mesma sala esperam a vez. */
    public static <T> T comLock(long roomId, Trecho<T> trecho) throws Exception {
        ReentrantLock lock = LOCKS.computeIfAbsent(roomId, id -> new ReentrantLock(true));
        lock.lock();
        try {
            return trecho.executar();
        } finally {
            lock.unlock();
        }
    }

    /**
     * Regra 5.6 (v2.10): troca de sala no update_reservation pega o lock das duas salas, sempre em ordem crescente
     * de room_id, para duas trocas em sentidos opostos nao travarem uma na outra. Mesma sala: um lock so.
     */
    public static <T> T comLocks(long salaA, long salaB, Trecho<T> trecho) throws Exception {
        if (salaA == salaB) {
            return comLock(salaA, trecho);
        }
        long primeira = Math.min(salaA, salaB);
        long segunda = Math.max(salaA, salaB);
        return comLock(primeira, () -> comLock(segunda, trecho));
    }
}
