package com.seatlock.simulation;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SimulationController {
    private final SimulationService simulations;

    public SimulationController(SimulationService simulations) {
        this.simulations = simulations;
    }

    @PostMapping("/api/events/{eventId}/simulate")
    public SimulationResponse simulate(@PathVariable long eventId, @Valid @RequestBody SimulationRequest request) {
        return simulations.simulate(eventId, request.seatId(), request.concurrency());
    }
}
