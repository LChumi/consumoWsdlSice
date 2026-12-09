package com.cumpleanos.consumowsdl.controller;

import com.cumpleanos.consumowsdl.models.ComprobElecGrande;
import com.cumpleanos.consumowsdl.models.ResultadoEnvio;
import com.cumpleanos.consumowsdl.services.ComprobElecGrandeService;
import com.cumpleanos.consumowsdl.services.ProcesamientoComprobanteService;
import com.cumpleanos.consumowsdl.services.SpringConsumoService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/apiWsdl")
@CrossOrigin("*")
@RequiredArgsConstructor
@Slf4j
public class SoapController {

    private static final Pattern CLAVE_XML = Pattern.compile("<claveAcceso>\\s*(\\d{49})\\s*</claveAcceso>");

    private final SpringConsumoService springConsumoService;
    private final ComprobElecGrandeService service;
    private final ProcesamientoComprobanteService procesamiento;

    @PostMapping("/obtieneAutorizacion")
    public ResponseEntity<?> obtieneAutorizacion(@RequestParam String clave) {
        try {
            String response = springConsumoService.obtenerAutoriizacion(clave);
            if (springConsumoService.validarClaveAcceso(response)) {
                return ResponseEntity.ok("AUTORIZADO");
            }
            return ResponseEntity.ok("NO AUTORIZADO");
        } catch (Exception e) {
            log.error(e.getMessage());
            return ResponseEntity.status(HttpStatus.NO_CONTENT).build();
        }
    }

    /**
     * Reenvío manual desde el front. Mantiene el contrato actual:
     * 200 + texto plano con la respuesta (clave de 49 dígitos si se autorizó).
     */
    @PostMapping("/reenviarComprobante")
    public ResponseEntity<String> reenviarComprobante(@RequestBody String xml, @RequestParam String email) {
        Matcher m = CLAVE_XML.matcher(xml);
        ComprobElecGrande c = m.find() ? service.porClave(m.group(1)) : null;

        if (c == null) {
            log.warn("Reenvío manual sin comprobante asociado, no se guardará el resultado");
            try {
                return ResponseEntity.ok(springConsumoService.firmarXml(xml, email));
            } catch (Exception e) {
                log.error("Error al reenviar sin comprobante: {}", e.getMessage(), e);
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("Error de comunicación con el servicio de firma");
            }
        }

        return aRespuesta(procesamiento.procesar(c, xml, email));
    }

    @GetMapping("/envioComprobante/{idEmpresa}/{cco}")
    public ResponseEntity<String> enviarComprobante(@PathVariable Long idEmpresa, @PathVariable BigInteger cco) {
        ComprobElecGrande c = service.porCcoYEmpresa(cco, idEmpresa);
        if (c == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        return aRespuesta(procesamiento.procesar(c));
    }

    private ResponseEntity<String> aRespuesta(ResultadoEnvio r) {
        return switch (r.estado()) {
            case AUTORIZADO, RECHAZADO, OMITIDO -> ResponseEntity.ok(r.detalle());
            case EN_PROCESO -> ResponseEntity.status(HttpStatus.CONFLICT).body(r.detalle());
            case SIN_XML -> ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(r.detalle());
            case ERROR_COMUNICACION -> ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(r.detalle());
        };
    }
}
