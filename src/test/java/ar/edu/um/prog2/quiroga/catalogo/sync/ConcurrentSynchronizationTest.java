package ar.edu.um.prog2.quiroga.catalogo.sync;

import static ar.edu.um.prog2.quiroga.catalogo.sync.support.SyncFixtures.anaTorres;
import static ar.edu.um.prog2.quiroga.catalogo.sync.support.SyncFixtures.snapshot;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import ar.edu.um.prog2.quiroga.catalogo.TestcontainersConfiguration;
import ar.edu.um.prog2.quiroga.catalogo.professional.application.service.ProfessionalService;
import ar.edu.um.prog2.quiroga.catalogo.sync.application.service.SyncService;
import ar.edu.um.prog2.quiroga.catalogo.sync.domain.model.CatalogChanges;
import ar.edu.um.prog2.quiroga.catalogo.sync.domain.model.CatalogProfessional;
import ar.edu.um.prog2.quiroga.catalogo.sync.domain.model.CatalogVersions;
import ar.edu.um.prog2.quiroga.catalogo.sync.domain.model.SyncState;
import ar.edu.um.prog2.quiroga.catalogo.sync.domain.ports.out.CatalogChangeFeed;
import ar.edu.um.prog2.quiroga.catalogo.sync.domain.ports.out.CatalogSnapshotClient;
import ar.edu.um.prog2.quiroga.catalogo.sync.domain.ports.out.SyncStateRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Dos sincronizaciones a la vez contra PostgreSQL real, como el listener de Kafka y el chequeo periódico. Sin el lock,
 * la lenta pisaba a la rápida (la versión retrocedía) y dos cargas iniciales chocaban al insertar.
 */
@SpringBootTest(properties = {"catedra.api-url=http://localhost:8090", "catedra.jwt=jwt-de-prueba",
        "catedra.sync-on-startup=false", "catedra.sync-polling=false"})
@Import(TestcontainersConfiguration.class)
@Timeout(60)
class ConcurrentSynchronizationTest {

    // Cuánto espera la primera a ver si otra entra al mismo tiempo: con el lock, nunca entra.
    private static final long OVERLAP_MILLIS = 500;

    @MockitoBean
    private CatalogSnapshotClient catalogSnapshotClient;

    @MockitoBean
    private CatalogChangeFeed catalogChangeFeed;

    @Autowired
    private SyncService syncService;

    @Autowired
    private SyncStateRepository syncStateRepository;

    @Autowired
    private ProfessionalService professionalService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @AfterEach
    void clean() {
        jdbcTemplate.execute("TRUNCATE sync_state, categories, professionals, weekly_schedules");
    }

    @Test
    void twoInitialLoadsFetchOnlyOneSnapshotAndNoneFails() throws Exception {
        CountDownLatch bothInside = new CountDownLatch(2);
        doAnswer(invocation -> {
            bothInside.countDown();
            bothInside.await(OVERLAP_MILLIS, TimeUnit.MILLISECONDS);
            return snapshot(5);
        }).when(catalogSnapshotClient).fetchSnapshot();

        CompletableFuture<SyncState> startup = CompletableFuture.supplyAsync(syncService::initializeCatalog);
        CompletableFuture<SyncState> listener = CompletableFuture.supplyAsync(syncService::synchronizeChanges);

        assertThat(startup.get(30, TimeUnit.SECONDS).getSnapshotVersion()).isEqualTo(5L);
        assertThat(listener.get(30, TimeUnit.SECONDS).getSnapshotVersion()).isEqualTo(5L);
        verify(catalogSnapshotClient, times(1)).fetchSnapshot();
    }

    @Test
    void aSlowSynchronizationNeverTakesTheVersionBack() throws Exception {
        when(catalogSnapshotClient.fetchSnapshot()).thenReturn(snapshot(5));
        syncService.synchronizeSnapshot();
        CountDownLatch slowIsReading = new CountDownLatch(1);
        CountDownLatch slowMayContinue = new CountDownLatch(1);
        // La lenta ve publicada hasta la 6 y se demora leyendo; después la cátedra publica la 7, que deshabilita a Ana.
        when(catalogChangeFeed.findVersions()).thenReturn(published(6), published(7));
        when(catalogChangeFeed.findChanges(anyLong())).thenAnswer(invocation -> Optional.of(changesOfAna(invocation.getArgument(0))));
        when(catalogChangeFeed.findProfessionals(any()))
                .thenAnswer(invocation -> {
                    slowIsReading.countDown();
                    slowMayContinue.await();
                    return List.of(ana(true));
                })
                .thenReturn(List.of(ana(false)));

        CompletableFuture<SyncState> slow = CompletableFuture.supplyAsync(syncService::synchronizeChanges);
        assertThat(slowIsReading.await(10, TimeUnit.SECONDS)).isTrue();
        CompletableFuture<SyncState> fast = CompletableFuture.supplyAsync(syncService::synchronizeChanges);
        // La segunda espera a la primera: sin el lock terminaría acá, y la lenta la pisaría después.
        assertThatThrownBy(() -> fast.get(OVERLAP_MILLIS, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
        slowMayContinue.countDown();

        assertThat(slow.get(30, TimeUnit.SECONDS).getSnapshotVersion()).isEqualTo(6L);
        assertThat(fast.get(30, TimeUnit.SECONDS).getSnapshotVersion()).isEqualTo(7L);
        assertThat(syncStateRepository.findSyncState()).get().extracting("snapshotVersion").isEqualTo(7L);
        assertThat(professionalService.findProfessionalById(201L).getEnabled()).isFalse();
    }

    private static Optional<CatalogVersions> published(long version) {
        return Optional.of(CatalogVersions.builder().currentVersion(version).oldestAvailableVersion(1L).build());
    }

    private static CatalogChanges changesOfAna(long version) {
        return CatalogChanges.builder().version(version).professionalIds(List.of(201L)).build();
    }

    private static CatalogProfessional ana(boolean enabled) {
        CatalogProfessional ana = anaTorres();
        ana.setEnabled(enabled);
        return ana;
    }
}
