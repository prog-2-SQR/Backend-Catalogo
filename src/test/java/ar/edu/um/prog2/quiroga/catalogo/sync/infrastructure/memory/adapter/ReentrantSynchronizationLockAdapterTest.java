package ar.edu.um.prog2.quiroga.catalogo.sync.infrastructure.memory.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import ar.edu.um.prog2.quiroga.catalogo.sync.application.exception.SyncException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class ReentrantSynchronizationLockAdapterTest {

    private final ReentrantSynchronizationLockAdapter lock = new ReentrantSynchronizationLockAdapter();

    @Test
    void returnsTheResultOfTheSynchronization() {
        assertThat(lock.<String>exclusively(() -> "versión 7")).isEqualTo("versión 7");
    }

    @Test
    void aSecondThreadWaitsUntilTheFirstOneEnds() throws Exception {
        CountDownLatch firstIsInside = new CountDownLatch(1);
        CountDownLatch firstMayEnd = new CountDownLatch(1);
        CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> lock.exclusively(() -> {
            firstIsInside.countDown();
            awaitQuietly(firstMayEnd);
            return "primero";
        }));
        assertThat(firstIsInside.await(10, TimeUnit.SECONDS)).isTrue();

        CompletableFuture<String> second = CompletableFuture.supplyAsync(() -> lock.exclusively(() -> "segundo"));
        assertThatThrownBy(() -> second.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);

        firstMayEnd.countDown();
        assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo("primero");
        assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo("segundo");
    }

    @Test
    void theSameThreadCanAskForItAgain() {
        assertThat(lock.<String>exclusively(() -> lock.exclusively(() -> "snapshot dentro de la incremental")))
                .isEqualTo("snapshot dentro de la incremental");
    }

    @Test
    void aFailureReleasesTheLock() throws Exception {
        assertThatThrownBy(() -> lock.exclusively(() -> {
            throw new SyncException("No se pudo leer el Redis de la cátedra");
        })).isInstanceOf(SyncException.class);

        assertThat(CompletableFuture.supplyAsync(() -> lock.exclusively(() -> "sigue")).get(10, TimeUnit.SECONDS)).isEqualTo("sigue");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
