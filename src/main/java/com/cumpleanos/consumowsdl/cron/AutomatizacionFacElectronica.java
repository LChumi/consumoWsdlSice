package com.cumpleanos.consumowsdl.cron;

import com.cumpleanos.consumowsdl.models.CComfac;
import com.cumpleanos.consumowsdl.models.ComprobElecGrande;
import com.cumpleanos.consumowsdl.models.XmlFac;
import com.cumpleanos.consumowsdl.repository.ProcedureOracleRepository;
import com.cumpleanos.consumowsdl.services.CComfacService;
import com.cumpleanos.consumowsdl.services.ComprobElecGrandeService;
import com.cumpleanos.consumowsdl.services.SpringConsumoService;
import com.cumpleanos.consumowsdl.services.XmlFacService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Slf4j
public class AutomatizacionFacElectronica {

    private final ComprobElecGrandeService comprobanteService;
    private final ProcedureOracleRepository oracleRepository;
    private final CComfacService cComfacService;
    private final XmlFacService xmlFacService;
    private final SpringConsumoService consumoService;

    @Value("${facturacion.hilos:4}")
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

            List<CompletableFuture<Void>> tareas = comprobantes.stream()
                    .map(c -> CompletableFuture.runAsync(() -> {
                        if (shuttingDown) return;
                        if (procesarComprobante(c)) ok.incrementAndGet();
                        else errores.incrementAndGet();
                    }, pool))
                    .toList();

            CompletableFuture.allOf(tareas.toArray(new CompletableFuture[0])).join();

            log.info("========== Fin | OK: {} | Errores: {} | Total: {} | Tiempo: {}ms ==========",
                    ok.get(), errores.get(), total, System.currentTimeMillis() - inicio);
        } catch (Exception e) {
            log.error("Error general en gestionFactura: {}", e.getMessage(), e);
        }
    }

    private boolean tieneError(ComprobElecGrande c) {
        return c.getXmlf_error() != null && !c.getXmlf_error().isBlank();
    }

    private boolean procesarComprobante(ComprobElecGrande original) {
        ComprobElecGrande c = original;
        try {
            if (sinXml(c)) {
                oracleRepository.crearXml(c.getXmlf_empresa(), c.getCco_codigo().toString(), c.getXml_tipoComprobante());
                c = comprobanteService.porCco(c.getCco_codigo());
                if (c == null || sinXml(c)) {
                    log.warn("XML no disponible tras crearlo, queda para la próxima corrida → cco: {}", original.getCco_codigo());
                    return false;
                }
            }

            String respuesta = enviarXml(c);
            if (respuesta == null) return false;
            if (validarClaveAcceso(respuesta)) {
                guardarAutorizacion(c.getCco_codigo(), c.getXmlf_empresa(), respuesta);
                guardarAutorizacionXmlFac(c.getCco_codigo(), c.getXmlf_empresa(), respuesta);
                log.info("AUTORIZADO: {} | cco: {}", c.getXmlf_comprobante(), c.getCco_codigo());
                return true;
            }

            log.error("RECHAZADO: {} | cco: {} | respuesta: {}", c.getXmlf_comprobante(), c.getCco_codigo(), respuesta);
            guardarErrorXmlFac(c.getCco_codigo(), c.getXmlf_empresa(), respuesta);
            return false;

        } catch (Exception e) {
            log.error("Error procesando cco: {} | empresa: {} | {}", original.getCco_codigo(), original.getXmlf_empresa(), e.getMessage(), e);
            return false;
        }
    }

    private boolean sinXml(ComprobElecGrande c) {
        return c.getXmlf_caracter() == null || c.getXmlf_caracter().isBlank();
    }

    private String enviarXml(ComprobElecGrande c) {
        try {
            return consumoService.firmarXml(c.getXmlf_caracter(), c.getCli_mail());
        } catch (Exception e) {
            log.error("Error de comunicación al firmar → cco: {} | {}", c.getCco_codigo(), e.getMessage(), e);
            return null;
        }
    }

    private void guardarErrorXmlFac(BigInteger cco, Long empresa, String error) {
        try {
            XmlFac xml = xmlFacService.porIdYEmpresa(cco, empresa);
            if (xml != null) {
                xmlFacService.actualizarPorComprobante(xml.getXmlfCcoComproba(), error, xml.getXmlfEmpresa());
            }
        } catch (Exception e) {
            log.error("Error guardando error en XMLFAC → cco: {} | empresa: {} | {}", cco, empresa, e.getMessage(), e);
        }
    }

    private void guardarAutorizacionXmlFac(BigInteger cco, Long empresa, String auth) {
        try {
            XmlFac xml = xmlFacService.porIdYEmpresa(cco, empresa);
            if (xml != null) {
                xmlFacService.actualizarAutorizacion(xml.getXmlfCcoComproba(), auth, xml.getXmlfEmpresa());
            }
        } catch (Exception e) {
            log.error("Error procesando cco: {} | empresa: {} | {}", cco, empresa, e.getMessage(), e);
        }
    }

    private void guardarAutorizacion(BigInteger cco, Long empresa, String autorizacion) {
        try {
            CComfac cfac = cComfacService.porCcoYEmpresa(cco, empresa);
            if (cfac != null) {
                cComfacService.actualizarPorCcoEmpresa(cco, empresa, autorizacion);
            }
        } catch (Exception e) {
            log.error("Error guardando autorización en CCOMFAC → cco: {} | empresa: {} | {}", cco, empresa, e.getMessage(), e);
        }
    }

    private boolean validarClaveAcceso(String claveAcceso) {
        if (claveAcceso == null || claveAcceso.length() != 49) return false;
        return claveAcceso.matches("\\d{49}");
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