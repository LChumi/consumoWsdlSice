package com.cumpleanos.consumowsdl.repository;

import com.cumpleanos.consumowsdl.models.enums.TipoDoc;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Repository;

import javax.persistence.EntityManager;
import javax.persistence.ParameterMode;
import javax.persistence.StoredProcedureQuery;

@Slf4j
@Repository
@RequiredArgsConstructor
public class ProcedureOracleRepository {

    private final EntityManager entityManager;

    public Integer crearXml(Long empresa, String comprobante, int tipoDoc) {
        TipoDoc proc = switch (tipoDoc) {
            case 1 -> TipoDoc.CREA_XML_FAC;
            case 2 -> TipoDoc.CREA_XML_NCC;
            case 3 -> TipoDoc.CREA_XML_RET;
            case 4 -> TipoDoc.CREA_XML_GUI;
            case 5 -> TipoDoc.CREA_XML_LIQ;
            default -> throw new IllegalArgumentException("Tipo de comprobante no soportado: " + tipoDoc);
        };

        StoredProcedureQuery q = entityManager.createStoredProcedureQuery("PRG_USR.AST_SRI." + proc);
        q.registerStoredProcedureParameter("PN_EMPRESA", Long.class, ParameterMode.IN);
        q.registerStoredProcedureParameter("PN_CCOMPROBA", String.class, ParameterMode.IN);
        q.registerStoredProcedureParameter("PN_ESTADO", Integer.class, ParameterMode.OUT);
        q.setParameter("PN_EMPRESA", empresa);
        q.setParameter("PN_CCOMPROBA", comprobante);
        q.execute();

        Integer estado = (Integer) q.getOutputParameterValue("PN_ESTADO");
        log.debug("{} → empresa: {} | cco: {} | estado: {}", proc, empresa, comprobante, estado);
        return estado;
    }
}
