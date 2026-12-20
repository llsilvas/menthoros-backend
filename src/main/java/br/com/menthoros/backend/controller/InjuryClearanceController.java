package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.dto.input.ObservacaoLesaoInputDto;
import br.com.menthoros.backend.dto.input.ReporteLesaoInputDto;
import br.com.menthoros.backend.dto.input.SinalLiberacaoInputDto;
import br.com.menthoros.backend.dto.output.ReporteLesaoOutputDto;
import br.com.menthoros.backend.security.AuthenticatedAtletaResolver;
import br.com.menthoros.backend.services.InjuryClearanceService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Reporte de lesão do atleta e decisão do treinador (add-injury-clearance-flow). Os {@code /me} resolvem o
 * atleta pelo token <strong>aqui, fora da transação do serviço</strong>: dentro de uma transação aberta o
 * resolver carrega o {@code Atleta} e a trava de linha devolveria a instância velha (design D7).
 *
 * <p>Os {@code /{id}} não levam {@code @RequireTenant}: o {@code 404} para atleta de outro tenant vem do
 * lookup por {@code findByIdAndTenantId}; a anotação responderia {@code 403} antes dele.</p>
 */
@RestController
@RequestMapping("/api/v1/atletas")
@RequiredArgsConstructor
@Tag(name = "injury-clearance", description = "Reporte de lesão do atleta e liberação pelo treinador")
public class InjuryClearanceController {

    private final InjuryClearanceService service;
    private final AuthenticatedAtletaResolver atletaResolver;

    @PostMapping("/me/lesao")
    @PreAuthorize("hasRole('ATLETA')")
    @Operation(summary = "Atleta reporta lesão",
            description = "Sem lesão ativa grava a lesão e exige a descrição; com lesão ativa só registra o reporte "
                    + "e cancela o pedido de liberação pendente. Resolve o atleta do token.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Estado gravado: temLesao e descricaoLesao"),
            @ApiResponse(responseCode = "400", description = "Descrição ausente sem lesão ativa ou acima de 500 caracteres"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado"),
            @ApiResponse(responseCode = "403", description = "Sem permissão (requer ATLETA)")
    })
    public ResponseEntity<ReporteLesaoOutputDto> reportar(@Valid @RequestBody(required = false) ReporteLesaoInputDto input) {
        UUID atletaId = atletaResolver.resolverAtletaIdAtual();
        return ResponseEntity.ok(service.report(atletaId, input == null ? null : input.descricao()));
    }

    @PostMapping("/me/lesao/sinal-liberacao")
    @PreAuthorize("hasRole('ATLETA')")
    @Operation(summary = "Atleta sinaliza melhora",
            description = "Cria um pedido de liberação pendente; nunca altera a lesão nem a carga.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Pedido registrado"),
            @ApiResponse(responseCode = "409", description = "code = SEM_LESAO_ATIVA ou PEDIDO_JA_PENDENTE"),
            @ApiResponse(responseCode = "403", description = "Sem permissão (requer ATLETA)")
    })
    public ResponseEntity<Void> sinalizarMelhora(@Valid @RequestBody SinalLiberacaoInputDto input) {
        UUID atletaId = atletaResolver.resolverAtletaIdAtual();
        service.requestClearance(atletaId, input.tipo());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/lesao/liberacao")
    @PreAuthorize("hasAnyRole('TECNICO', 'ADMIN')")
    @Operation(summary = "Treinador confirma a liberação da lesão",
            description = "Com ou sem pedido do atleta. Exige a ciência dos reportes pendentes.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Lesão liberada"),
            @ApiResponse(responseCode = "404", description = "Atleta não encontrado no tenant"),
            @ApiResponse(responseCode = "409", description = "code = SEM_LESAO_ATIVA, LESAO_REPORTADA_NAO_VISTA ou SEM_PEDIDO_PENDENTE"),
            @ApiResponse(responseCode = "403", description = "Sem permissão (requer TECNICO/ADMIN)")
    })
    public ResponseEntity<Void> liberar(@Parameter(description = "ID do atleta") @PathVariable UUID id,
                                        @Valid @RequestBody(required = false) ObservacaoLesaoInputDto input) {
        service.confirm(id, input == null ? null : input.observacao());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/lesao/sinal-liberacao/recusa")
    @PreAuthorize("hasAnyRole('TECNICO', 'ADMIN')")
    @Operation(summary = "Treinador recusa o pedido de liberação",
            description = "A lesão continua ativa; a observação fica só no evento.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Pedido recusado"),
            @ApiResponse(responseCode = "404", description = "Atleta não encontrado no tenant"),
            @ApiResponse(responseCode = "409", description = "code = SEM_PEDIDO_PENDENTE"),
            @ApiResponse(responseCode = "403", description = "Sem permissão (requer TECNICO/ADMIN)")
    })
    public ResponseEntity<Void> recusar(@Parameter(description = "ID do atleta") @PathVariable UUID id,
                                        @Valid @RequestBody(required = false) ObservacaoLesaoInputDto input) {
        service.decline(id, input == null ? null : input.observacao());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/lesao/ciencia")
    @PreAuthorize("hasAnyRole('TECNICO', 'ADMIN')")
    @Operation(summary = "Treinador dá ciência da lesão reportada",
            description = "Idempotente: uma ciência cobre todos os reportes pendentes; sem reporte em aberto responde 204 sem gravar.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "Ciência registrada ou nada a registrar"),
            @ApiResponse(responseCode = "404", description = "Atleta não encontrado no tenant"),
            @ApiResponse(responseCode = "403", description = "Sem permissão (requer TECNICO/ADMIN)")
    })
    public ResponseEntity<Void> darCiencia(@Parameter(description = "ID do atleta") @PathVariable UUID id) {
        service.acknowledge(id);
        return ResponseEntity.noContent().build();
    }
}
