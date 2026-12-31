package io.github.AndreyKhalin;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.*;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping(value = "/api/v1/transactions", produces = MediaType.APPLICATION_JSON_VALUE)
@ApiResponses({
    @ApiResponse(responseCode = "200", description = "Saved decision",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = Result.class),
            examples = @ExampleObject(value = """
                {"transactionId":"tx-demo-001","riskScore":40,"decision":"REVIEW",
                 "triggeredRules":[{"code":"HIGH_AMOUNT","points":40,"reason":"Amount exceeds EUR limit"}]}
                """))),
    @ApiResponse(responseCode = "400", description = "Invalid transaction or transaction ID",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = Api.ApiError.class),
            examples = @ExampleObject(value = "{\"error\":\"Invalid transaction\"}"))),
    @ApiResponse(responseCode = "406", description = "Accept must allow application/json", content = @Content),
    @ApiResponse(responseCode = "500", description = "Internal server error",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = Api.ApiError.class),
            examples = @ExampleObject(value = "{\"error\":\"Internal server error\"}"))),
    @ApiResponse(responseCode = "503", description = "Storage temporarily unavailable",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = Api.ApiError.class),
            examples = @ExampleObject(value = "{\"error\":\"Storage unavailable\"}")))
})
class Api {
    record ApiError(String error) {}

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
    @ApiResponse(responseCode = "409", description = "Transaction ID already used with different data",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
            examples = @ExampleObject(value = "{\"error\":\"Transaction ID conflict\"}")))
    @PostMapping(value = "/evaluate", consumes = "application/json")
    Result evaluate(HttpServletRequest request) {
        byte[] body;
        try {
            body = request.getInputStream().readNBytes(Input.MAX_BYTES + 1);
        } catch (IOException e) {
            throw new Input.Invalid();
        }
        return service.evaluate(Input.parse(body));
    }

    @Operation(summary = "Read a saved decision by transaction ID")
    @ApiResponse(responseCode = "404", description = "No saved decision for this transaction ID",
        content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiError.class),
            examples = @ExampleObject(value = "{\"error\":\"Transaction not found\"}")))
    @GetMapping("/{id}/result")
    ResponseEntity<?> result(@PathVariable String id) {
        var saved = service.result(Input.id(id));
        if (saved.isEmpty()) {
            return ResponseEntity.status(404).body(new ApiError("Transaction not found"));
        }
        return ResponseEntity.ok(saved.get());
    }

    @ExceptionHandler(Input.Invalid.class)
    ResponseEntity<ApiError> invalid() {
        return ResponseEntity.badRequest().body(new ApiError("Invalid transaction"));
    }

    @ExceptionHandler(EvaluationService.Conflict.class)
    ResponseEntity<ApiError> conflict() {
        return ResponseEntity.status(409).body(new ApiError("Transaction ID conflict"));
    }

    @ExceptionHandler({CannotCreateTransactionException.class, DataAccessResourceFailureException.class,
            TransientDataAccessResourceException.class, QueryTimeoutException.class})
    ResponseEntity<ApiError> unavailable() {
        return ResponseEntity.status(503).body(new ApiError("Storage unavailable"));
    }

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiError> internalError() {
        return ResponseEntity.internalServerError().body(new ApiError("Internal server error"));
    }
}
