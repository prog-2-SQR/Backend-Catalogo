package ar.edu.um.prog2.quiroga.catalogo.sync.infrastructure.memory.adapter;

import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

import ar.edu.um.prog2.quiroga.catalogo.sync.domain.ports.out.SynchronizationLock;
import org.springframework.stereotype.Component;

/**
 * Lock en memoria: alcanza porque corre una sola instancia del catálogo. Con varias haría falta uno compartido (por
 * ejemplo, un advisory lock de PostgreSQL), y se cambiaría solo este adapter.
 * Reentrante, porque la sincronización incremental puede terminar pidiendo el snapshot completo en el mismo hilo.
 */
@Component
public class ReentrantSynchronizationLockAdapter implements SynchronizationLock {

    private final ReentrantLock lock = new ReentrantLock();

    @Override
    public <T> T exclusively(Supplier<T> synchronization) {
        lock.lock();
        try {
            return synchronization.get();
        } finally {
            // En finally: si la sincronización falla, el lock se libera igual y la próxima puede intentarlo.
            lock.unlock();
        }
    }
}
