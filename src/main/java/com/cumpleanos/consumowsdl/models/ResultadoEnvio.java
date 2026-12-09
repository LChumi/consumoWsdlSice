package com.cumpleanos.consumowsdl.models;

import com.cumpleanos.consumowsdl.models.enums.EstadoEnvio;

public record ResultadoEnvio(EstadoEnvio estado, String detalle) {
}
