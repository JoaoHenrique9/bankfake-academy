package com.bankfake.ops.fault;

import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/faults")
public class FaultController {

    public record InjectRequest(String faultId, Map<String, String> params, Integer durationSeconds) {
    }

    private final FaultService service;

    public FaultController(FaultService service) {
        this.service = service;
    }

    @GetMapping("/catalog")
    public List<FaultDescriptor> catalog() {
        return service.catalog();
    }

    @GetMapping("/active")
    public List<ActiveFault> active() {
        return service.active();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ActiveFault inject(@RequestBody InjectRequest request) {
        return service.inject(request.faultId(), request.params(), request.durationSeconds());
    }

    @DeleteMapping("/{activeId}")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void correct(@PathVariable String activeId) {
        service.correct(activeId);
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void correctAll() {
        service.correctAll();
    }
}
