package com.cumpleanos.consumowsdl.repository;

import com.cumpleanos.consumowsdl.models.ComprobElecGrande;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigInteger;
import java.util.List;

public interface ComprobElecGrandeRepository extends JpaRepository<ComprobElecGrande, BigInteger> {

    @Query("SELECT V FROM ComprobElecGrande V WHERE V.cco_fecha >= current_date - 90 ORDER BY V.cco_fecha ASC")
    List<ComprobElecGrande> findAllByCco_fecha();

    @Query("SELECT V FROM ComprobElecGrande V WHERE V.xmlf_empresa = :empresa AND V.cco_fecha >= current_date - 90")
    List<ComprobElecGrande> findAllByXmlf_empresa(@Param("empresa") Long empresa);

    @Query("SELECT V FROM ComprobElecGrande V WHERE V.cco_codigo = :id AND V.xmlf_empresa = :empresa")
    ComprobElecGrande findByCco_codigoAndXmlf_empresa(@Param("id") BigInteger id, @Param("empresa") Long empresa);

    @Query("SELECT V FROM ComprobElecGrande V WHERE V.cco_codigo = :id")
    ComprobElecGrande findByCco_codigo(@Param("id") BigInteger id);

    @Query("SELECT V FROM ComprobElecGrande V WHERE V.xmlf_clave = :clave")
    ComprobElecGrande findByXmlf_clave(@Param("clave") String clave);
}