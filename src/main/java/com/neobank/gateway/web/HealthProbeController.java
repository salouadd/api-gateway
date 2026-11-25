package com.neobank.gateway.web;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Sonde minimale pour le conteneur ; les endpoints Actuator restent réservés aux administrateurs. */
@RestController
public class HealthProbeController {

    @GetMapping("/healthz")
    public ResponseEntity<Void> health() {
        return ResponseEntity.ok().build();
    }
}
