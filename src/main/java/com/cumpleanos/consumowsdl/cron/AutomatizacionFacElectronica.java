package com.cumpleanos.consumowsdl.cron;

import com.cumpleanos.consumowsdl.models.ComprobElecGrande;
import com.cumpleanos.consumowsdl.models.ResultadoEnvio;
import com.cumpleanos.consumowsdl.services.ComprobElecGrandeService;
import com.cumpleanos.consumowsdl.services.ProcesamientoComprobanteService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Component
@RequiredArgsConstructor
@Slf4j
public class AutomatizacionFacElectronica {

    private final ComprobElecGrandeService comprobanteService;
    private final ProcesamientoComprobanteService procesamiento;

    @Value("${facturacion.hilos:1}")
    private int hilos;

    private ExecutorService pool;
    private volatile boolean shuttingDown = false;

    @PostConstruct
    void init() {
        pool = Executors.newFixedThreadPool(hilos);
    }

    @Scheduled(cron = "${cron.expression.15min}")
    public void gestionFactura() {
        if (shuttingDown) return;

        long inicio = System.currentTimeMillis();
        try {
            List<ComprobElecGrande> comprobantes = new ArrayList<>(comprobanteService.listar());
            if (comprobantes.isEmpty()) {
                log.info("No hay comprobantes pendientes.");
                return;
            }

            // Primero los nunca intentados (más antiguos primero), al final los que ya fallaron
            comprobantes.sort(Comparator
                    .comparing(this::tieneError)
                    .thenComparing(ComprobElecGrande::getCco_fecha));

            int total = comprobantes.size();
            log.info("Comprobantes a procesar: {} | hilos: {}", total, hilos);

            AtomicInteger ok = new AtomicInteger();
            AtomicInteger errores = new AtomicInteger();
            AtomicInteger omitidos = new AtomicInteger();

            List<CompletableFuture<Void>> tareas = comprobantes.stream()
                    .map(c -> CompletableFuture.runAsync(() -> {
                        if (shuttingDown) return;
                        ResultadoEnvio r = procesamiento.procesar(c);
                        switch (r.estado()) {
                            case AUTORIZADO -> ok.incrementAndGet();
                            case OMITIDO, EN_PROCESO -> omitidos.incrementAndGet();
                            default -> errores.incrementAndGet();
                        }
                    }, pool))
                    .toList();

            CompletableFuture.allOf(tareas.toArray(new CompletableFuture[0])).join();

            log.info("========== Fin | OK: {} | Errores: {} | Omitidos: {} | Total: {} | Tiempo: {}ms ==========",
                    ok.get(), errores.get(), omitidos.get(), total, System.currentTimeMillis() - inicio);
        } catch (Exception e) {
            log.error("Error general en gestionFactura: {}", e.getMessage(), e);
        }
    }

    private boolean tieneError(ComprobElecGrande c) {
        return c.getXmlf_error() != null && !c.getXmlf_error().isBlank();
    }

    @PreDestroy
    public void onDestroy() {
        shuttingDown = true;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(30, TimeUnit.SECONDS)) pool.shutdownNow();
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
        log.info("Shutdown detectado → scheduler detenido");
    }
}
