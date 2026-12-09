package com.cumpleanos.consumowsdl.services;

import com.cumpleanos.consumowsdl.models.CComfac;
import com.cumpleanos.consumowsdl.models.ComprobElecGrande;
import com.cumpleanos.consumowsdl.models.ResultadoEnvio;
import com.cumpleanos.consumowsdl.models.XmlFac;
import com.cumpleanos.consumowsdl.models.enums.EstadoEnvio;
import com.cumpleanos.consumowsdl.repository.ProcedureOracleRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigInteger;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lógica única de envío de comprobantes: la usan el cron y el reenvío manual.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProcesamientoComprobanteService {

    private final ComprobElecGrandeService comprobanteService;
    private final ProcedureOracleRepository oracleRepository;
    private final CComfacService cComfacService;
    private final XmlFacService xmlFacService;
    private final SpringConsumoService consumoService;

    /** Comprobantes que se están enviando en este momento (cron o manual). */
    private final Set<BigInteger> enProceso = ConcurrentHashMap.newKeySet();

    /** Envío desde el cron: usa XML y correo de la vista. */
    public ResultadoEnvio procesar(ComprobElecGrande c) {
        return procesar(c, null, null);
    }

    /** Envío manual: el XML y el correo enviados por el front reemplazan a los de la vista. */
    public ResultadoEnvio procesar(ComprobElecGrande original, String xmlManual, String emailManual) {
        BigInteger cco = original.getCco_codigo();
        if (!enProceso.add(cco)) {
            log.info("Ya en proceso, se omite → cco: {}", cco);
            return new ResultadoEnvio(EstadoEnvio.EN_PROCESO, "El comprobante ya se está enviando");
        }
        try {
            ComprobElecGrande actual = original;

            // Envío del cron: la lista puede estar desactualizada, se relee de la vista
            if (xmlManual == null) {
                actual = comprobanteService.porCco(cco);
                if (actual == null) {
                    log.info("Ya no está pendiente (autorizado mientras corría la lista), se omite → cco: {}", cco);
                    return new ResultadoEnvio(EstadoEnvio.OMITIDO, "El comprobante ya no está pendiente");
                }
            }
            return ejecutar(actual, xmlManual, emailManual);
        } finally {
            enProceso.remove(cco);
        }
    }

    private ResultadoEnvio ejecutar(ComprobElecGrande original, String xmlManual, String emailManual) {
        ComprobElecGrande c = original;
        try {
            // Crear el XML solo si no viene del front y la vista no lo tiene
            if (isBlank(xmlManual) && sinXml(c)) {
                Integer estado = oracleRepository.crearXml(c.getXmlf_empresa(), c.getCco_codigo().toString(), c.getXml_tipoComprobante());
                c = comprobanteService.porCco(c.getCco_codigo());
                if (c == null || sinXml(c)) {
                    log.warn("XML no disponible tras crearlo → cco: {} | estado procedure: {}", original.getCco_codigo(), estado);
                    return new ResultadoEnvio(EstadoEnvio.SIN_XML, "No se pudo generar el XML (estado " + estado + ")");
                }
            }

            String xml = !isBlank(xmlManual) ? xmlManual : c.getXmlf_caracter();
            String correo = !isBlank(emailManual) ? emailManual : c.getCli_mail();

            String respuesta;
            try {
                respuesta = consumoService.firmarXml(xml, correo);
            } catch (Exception e) {
                log.error("Error de comunicación al firmar → cco: {} | {}", c.getCco_codigo(), e.getMessage(), e);
                return new ResultadoEnvio(EstadoEnvio.ERROR_COMUNICACION, "Error de comunicación con el servicio de firma");
            }

            if (isBlank(respuesta)) {
                log.warn("Respuesta vacía del servicio de firma → {} | cco: {}", c.getXmlf_comprobante(), c.getCco_codigo());
                return new ResultadoEnvio(EstadoEnvio.ERROR_COMUNICACION, "Respuesta vacía del servicio de firma");
            }

            if (validarClaveAcceso(respuesta)) {
                guardarAutorizacion(c.getCco_codigo(), c.getXmlf_empresa(), respuesta);
                guardarAutorizacionXmlFac(c.getCco_codigo(), c.getXmlf_empresa(), respuesta);
                log.info("AUTORIZADO: {} | cco: {}", c.getXmlf_comprobante(), c.getCco_codigo());
                return new ResultadoEnvio(EstadoEnvio.AUTORIZADO, respuesta);
            }

            log.error("RECHAZADO: {} | cco: {} | respuesta: {}", c.getXmlf_comprobante(), c.getCco_codigo(), respuesta);
            guardarErrorXmlFac(c.getCco_codigo(), c.getXmlf_empresa(), respuesta);
            return new ResultadoEnvio(EstadoEnvio.RECHAZADO, respuesta);

        } catch (Exception e) {
            log.error("Error procesando cco: {} | empresa: {} | {}", original.getCco_codigo(), original.getXmlf_empresa(), e.getMessage(), e);
            return new ResultadoEnvio(EstadoEnvio.ERROR_COMUNICACION, "Error interno procesando el comprobante");
        }
    }

    private boolean sinXml(ComprobElecGrande c) {
        return isBlank(c.getXmlf_caracter());
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private boolean validarClaveAcceso(String claveAcceso) {
        return claveAcceso != null && claveAcceso.matches("\\d{49}");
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
            log.error("Error guardando autorización en XMLFAC → cco: {} | empresa: {} | {}", cco, empresa, e.getMessage(), e);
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
}
