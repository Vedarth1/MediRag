package com.medirag.diagnostic_service.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.medirag.diagnostic_service.dto.DocumentConversationDto.*;
import com.medirag.diagnostic_service.dto.PageResponse;
import com.medirag.diagnostic_service.entity.*;
import com.medirag.diagnostic_service.repository.*;
import com.medirag.diagnostic_service.security.JwtUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class DocumentConversationService {
    private static final int MAX_CONVERSATIONS = 100;
    private static final int MAX_TURNS = 100;
    private final DocumentConversationRepository conversations;
    private final DocumentTurnRepository turns;
    private final ScanUploadRepository scans;
    private final DocumentAnswerService answers;
    private final JwtUtil jwt;
    private final WorkspaceAdmission admission;
    private final TransactionTemplate transaction;
    private final ObjectMapper mapper;
    private final DocumentRequestRepository requests;
    @org.springframework.beans.factory.annotation.Autowired
    private WorkspaceQuota quota;
    @org.springframework.beans.factory.annotation.Value("${workspace.max-active-inferences:2}")
    private int maxActiveInferences = 2;

    @Transactional
    public Conversation create(Create request, String authHeader) {
        Long owner = owner(authHeader);
        admission.lock(owner);
        if (request.scanIds().size() > 3 || request.scanIds().isEmpty() || new HashSet<>(request.scanIds()).size() != request.scanIds().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        readyDocuments(owner, request.scanIds());
        if (conversations.countByOwnerId(owner) >= MAX_CONVERSATIONS) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        DocumentConversation item = new DocumentConversation();
        item.setOwnerId(owner);
        item.setTitle(request.title().strip());
        item.setScanIds(new ArrayList<>(request.scanIds()));
        item.setCreatedAt(LocalDateTime.now());
        item.setUpdatedAt(item.getCreatedAt());
        return response(conversations.save(item));
    }

    @Transactional(readOnly = true)
    public PageResponse<Conversation> list(String search, int page, int size, String authHeader) {
        Long owner = owner(authHeader);
        if (search != null && search.length() > 120) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        var pageable = paging(page, size, Sort.by(Sort.Direction.DESC, "updatedAt", "id"));
        return PageResponse.from((search == null || search.isBlank()
                ? conversations.findByOwnerId(owner, pageable)
                : conversations.findByOwnerIdAndTitleContainingIgnoreCase(owner, search.strip(), pageable)).map(this::response));
    }

    @Transactional(readOnly = true)
    public Conversation get(Long id, String authHeader) { return response(findOwned(id, owner(authHeader))); }

    @Transactional
    public Conversation rename(Long id, Rename request, String authHeader) {
        Long owner = owner(authHeader);
        admission.lock(owner);
        DocumentConversation conversation = lockOwned(id, owner);
        conversation.setTitle(request.title().strip());
        conversation.setUpdatedAt(LocalDateTime.now());
        return response(conversation);
    }

    @Transactional(readOnly = true)
    public PageResponse<Turn> history(Long id, int page, int size, String authHeader) {
        findOwned(id, owner(authHeader));
        return PageResponse.from(turns.findByConversationId(id, paging(page, size, Sort.by("id"))).map(this::response));
    }

    @Transactional
    public void delete(Long id, String authHeader) {
        Long owner = owner(authHeader);
        admission.lock(owner);
        conversations.delete(lockOwned(id, owner));
    }

    @Transactional
    public void cancel(Long id, String authHeader) {
        Long owner = owner(authHeader);
        admission.lock(owner);
        DocumentConversation conversation = lockOwned(id, owner);
        if (conversation.getActiveToken() == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "No active request");
        conversation.setCancelRequested(true);
    }

    // External model and extraction calls occur outside a database transaction. Claim and finish are fenced.
    public Turn ask(Long id, Ask request, String authHeader) {
        return ask(id,request,authHeader,null);
    }

    public Turn ask(Long id, Ask request, String authHeader, String requestKey) {
        if (requestKey != null && !requestKey.matches("[A-Za-z0-9_-]{1,80}"))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid Idempotency-Key");
        String question = request.question().strip();
        Mode mode = request.mode() == null ? Mode.AUTO : request.mode();
        String fingerprint = requestKey == null ? null : fingerprint(question,mode);
        Long owner = owner(authHeader);
        String token = UUID.randomUUID().toString();
        Work work = Objects.requireNonNull(transaction.execute(status -> {
            admission.lock(owner);
            DocumentConversation conversation = lockOwned(id, owner);
            if (requestKey != null) {
                var prior = requests.findByConversationIdAndRequestKey(id,requestKey);
                if (prior.isPresent()) {
                    DocumentRequest reservation = prior.get();
                    if (!fingerprint.equals(reservation.getFingerprint()))
                        throw new ResponseStatusException(HttpStatus.CONFLICT,"Idempotency key was used for a different request");
                    if (reservation.getTurnId() == null)
                        throw new ResponseStatusException(HttpStatus.CONFLICT,"Request already admitted; its outcome is unavailable or still processing");
                    DocumentTurn previous = turns.findByIdAndConversationId(reservation.getTurnId(),id)
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,"Request outcome unavailable"));
                    return new Work(List.of(),List.of(),null,response(previous));
                }
                if (requests.countByConversationId(id) >= 200) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Request limit");
            }
            if (conversation.getActiveToken() != null && conversation.getActiveSince() != null
                    && conversation.getActiveSince().isAfter(LocalDateTime.now().minusMinutes(5))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Conversation already processing a question");
            }
            if (conversations.countByOwnerIdAndActiveSinceAfter(owner, LocalDateTime.now().minusMinutes(5)) >= maxActiveInferences)
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Inference concurrency limit");
            if (turns.countByConversationId(id) >= MAX_TURNS) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            List<ScanUpload> documents = readyDocuments(owner, conversation.getScanIds());
            if (quota != null) {
                boolean images = documents.stream().anyMatch(doc -> "IMAGE".equals(doc.getPipeline()));
                // AUTO may invoke vision when retrieval has no text; reserve the upper bound.
                quota.query(owner, mode == Mode.VISUAL || (mode != Mode.TEXT && images));
            }
            List<DocumentAnswerService.History> recent = new ArrayList<>(turns.findTop5ByConversationIdOrderByIdDesc(id).stream()
                    .map(t -> new DocumentAnswerService.History(t.getQuestion(), t.getAnswer())).toList());
            Collections.reverse(recent);
            conversation.setCancelRequested(false);
            conversation.setActiveToken(token);
            conversation.setActiveSince(LocalDateTime.now());
            Long reservationId = null;
            if (requestKey != null) {
                DocumentRequest reservation = new DocumentRequest();
                reservation.setConversation(conversation);
                reservation.setRequestKey(requestKey);
                reservation.setFingerprint(fingerprint);
                reservationId = requests.save(reservation).getId();
            }
            return new Work(documents, recent, reservationId, null);
        }));
        if (work.replay() != null) return work.replay();
        boolean committed = false;
        try {
            DocumentAnswerService.Result result = answers.answer(work.documents(), work.recent(), question, mode);
            if (quota != null && result.providerTokens() != null) {
                transaction.executeWithoutResult(status -> {
                    admission.lock(owner);
                    quota.recordProviderUsage(owner, result.providerTokens());
                });
            }
            Turn saved = Objects.requireNonNull(transaction.execute(status -> {
                admission.lock(owner);
                DocumentConversation conversation = lockOwned(id, owner);
                if (!token.equals(conversation.getActiveToken()) || conversation.isCancelRequested()) throw new ResponseStatusException(HttpStatus.CONFLICT);
                readyDocuments(owner, conversation.getScanIds());
                DocumentTurn turn = new DocumentTurn();
                turn.setConversation(conversation);
                turn.setQuestion(question);
                turn.setAnswer(result.answer());
                turn.setOutcome(result.outcome());
                turn.setCitationsJson(encode(result.citations()));
                turn.setCreatedAt(LocalDateTime.now());
                conversation.setUpdatedAt(turn.getCreatedAt());
                conversation.setActiveToken(null);
                conversation.setActiveSince(null);
                conversation.setCancelRequested(false);
                DocumentTurn persisted = turns.save(turn);
                if (work.reservationId() != null) {
                    var reservation = requests.findById(work.reservationId()).orElseThrow();
                    reservation.setTurnId(persisted.getId());
                }
                return response(persisted);
            }));
            committed = true;
            return saved;
        } finally {
            // A failure or deletion cannot leave a permanent in-flight claim or clear a newer claim.
            if (!committed) {
                try {
                    transaction.executeWithoutResult(status -> {
                        admission.lock(owner);
                        conversations.lockOwned(id, owner).filter(c -> token.equals(c.getActiveToken())).ifPresent(c -> {
                            c.setActiveToken(null);
                            c.setActiveSince(null);
                            c.setCancelRequested(false);
                        });
                    });
                } catch (RuntimeException ignored) {
                    // The five-minute claim timeout remains the recovery path if the database is unavailable.
                }
            }
        }
    }

    private record Work(List<ScanUpload> documents, List<DocumentAnswerService.History> recent, Long reservationId, Turn replay) {}

    private String fingerprint(String question, Mode mode) {
        try {
            byte[] bytes = (mode.name() + "\n" + question).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private List<ScanUpload> readyDocuments(Long owner, List<Long> ids) {
        List<ScanUpload> documents = scans.findByPatientIdAndIdIn(owner, ids);
        if (documents.size() != ids.size()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        if (documents.stream().anyMatch(s -> s.getStatus() != ScanUpload.ScanStatus.COMPLETED)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Select completed documents or images");
        Map<Long, ScanUpload> byId = new HashMap<>();
        documents.forEach(s -> byId.put(s.getId(), s));
        return ids.stream().map(byId::get).toList();
    }

    private DocumentConversation findOwned(Long id, Long owner) {
        return conversations.findByIdAndOwnerId(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    private DocumentConversation lockOwned(Long id, Long owner) {
        return conversations.lockOwned(id, owner).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    private Long owner(String header) { return jwt.extractUserId(header.substring(7)); }
    private PageRequest paging(int page, int size, Sort sort) {
        if (page < 0 || page > 10000 || size < 1 || size > 50) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return PageRequest.of(page, size, sort);
    }
    private Conversation response(DocumentConversation c) {
        return new Conversation(c.getId(), c.getTitle(), List.copyOf(c.getScanIds()), c.getCreatedAt(), c.getUpdatedAt());
    }
    private Turn response(DocumentTurn t) {
        try {
            List<Citation> citations = mapper.readValue(t.getCitationsJson(), new TypeReference<>() {});
            return new Turn(t.getId(), t.getQuestion(), t.getAnswer(), t.getOutcome(), citations, t.getCreatedAt());
        } catch (Exception ex) { throw new IllegalStateException("Invalid persisted citations"); }
    }
    private String encode(List<Citation> citations) {
        try { return mapper.writeValueAsString(citations); }
        catch (Exception ex) { throw new IllegalStateException("Unable to store citations"); }
    }
}
