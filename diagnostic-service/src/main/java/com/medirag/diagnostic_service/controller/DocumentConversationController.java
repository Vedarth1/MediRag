package com.medirag.diagnostic_service.controller;

import com.medirag.diagnostic_service.dto.DocumentConversationDto.*;
import com.medirag.diagnostic_service.dto.PageResponse;
import com.medirag.diagnostic_service.service.DocumentConversationService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/diagnostics/conversations")
@RequiredArgsConstructor
public class DocumentConversationController {
    private final DocumentConversationService service;

    @PostMapping @ResponseStatus(HttpStatus.CREATED)
    public Conversation create(@Valid @RequestBody Create request, @RequestHeader("Authorization") String auth) {
        return service.create(request, auth);
    }
    @GetMapping
    public PageResponse<Conversation> list(@RequestParam(required = false) String search,
            @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
            @RequestHeader("Authorization") String auth) { return service.list(search, page, size, auth); }
    @GetMapping("/{id}")
    public Conversation get(@PathVariable Long id, @RequestHeader("Authorization") String auth) { return service.get(id, auth); }
    @PutMapping("/{id}")
    public Conversation rename(@PathVariable Long id, @Valid @RequestBody Rename request,
            @RequestHeader("Authorization") String auth) { return service.rename(id, request, auth); }
    @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id, @RequestHeader("Authorization") String auth) { service.delete(id, auth); }
    @GetMapping("/{id}/turns")
    public PageResponse<Turn> history(@PathVariable Long id, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size, @RequestHeader("Authorization") String auth) {
        return service.history(id, page, size, auth);
    }
    @PostMapping("/{id}/cancel") @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@PathVariable Long id, @RequestHeader("Authorization") String auth) { service.cancel(id, auth); }
    @PostMapping("/{id}/turns") @ResponseStatus(HttpStatus.CREATED)
    public Turn ask(@PathVariable Long id, @Valid @RequestBody Ask request, @RequestHeader("Authorization") String auth,
                    @RequestHeader(value = "Idempotency-Key", required = false) String requestKey) {
        return service.ask(id,request,auth,requestKey);
    }
}
