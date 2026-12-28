package io.github.AndreyKhalin;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.*;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Map;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/transactions")
class Api {
    private final EvaluationService service;

    Api(EvaluationService service) {
        this.service = service;
    }

    @Operation(summary = "Evaluate a synthetic EUR attempt", requestBody =
        @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true, content =
            @Content(mediaType = "application/json", schema = @Schema(implementation = Transaction.class),
                examples = @ExampleObject(value = """
                    {"id":"tx-demo-001","cardId":"card-demo-001","amount":10000.01,
                     "country":"BG","timestamp":"2026-12-28T12:00:00Z"}
                    """))))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Saved decision",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = Result.class),
                    examples = @ExampleObject(value = """
                        {"transactionId":"tx-demo-001","riskScore":40,"decision":"REVIEW",
                         "triggeredRules":[{"code":"HIGH_AMOUNT","points":40,"reason":"Amount exceeds EUR limit"}]}
                        """)))
    @PostMapping(value = "/evaluate", consumes = "application/json")
    Result evaluate(HttpServletRequest request) throws IOException {
        return service.evaluate(Input.parse(request.getInputStream().readNBytes(Input.MAX_BYTES + 1)));
    }

    @GetMapping("/{id}/result")
    ResponseEntity<Result> result(@PathVariable String id) {
        return ResponseEntity.of(service.result(Input.id(id)));
    }

    @ExceptionHandler({Input.Invalid.class, IOException.class})
    ResponseEntity<?> invalid() {
        return ResponseEntity.badRequest().body(Map.of("error","Invalid transaction"));
    }

    @ExceptionHandler(EvaluationService.Conflict.class)
    ResponseEntity<?> conflict() {
        return ResponseEntity.status(409).body(Map.of("error","Transaction ID conflict"));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, IllegalStateException.class})
    ResponseEntity<?> unavailable() {
        return ResponseEntity.status(503).body(Map.of("error","Storage unavailable"));
    }
}
