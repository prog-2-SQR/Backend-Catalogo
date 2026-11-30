package ar.edu.um.prog2.quiroga.catalogo.sync.domain.ports.out;

import java.util.function.Supplier;

/**
 * Una sincronización por vez: el arranque, el listener de Kafka y el chequeo periódico corren en hilos distintos y
 * pueden dispararla al mismo tiempo. El que llega segundo espera, y al entrar lee la versión que dejó el primero.
 */
public interface SynchronizationLock {

    /** Ejecuta la sincronización sin que haya otra en curso. El mismo hilo puede volver a pedirlo mientras lo tiene. */
    <T> T exclusively(Supplier<T> synchronization);
}
