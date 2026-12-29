package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.dto.input.ExecucaoParcialInputDto;
import br.com.menthoros.backend.dto.input.PartialProposalConfirmInputDto;
import br.com.menthoros.backend.dto.input.PartialProposalInputDto;
import br.com.menthoros.backend.dto.input.FeedbackTreinoInputDto;
import br.com.menthoros.backend.dto.input.PularTreinoInputDto;
import br.com.menthoros.backend.dto.input.TreinoManualInputDto;
import br.com.menthoros.backend.dto.output.TreinoHojeDto;
import br.com.menthoros.backend.dto.output.TreinoPlanejadoOutputDto;
import br.com.menthoros.backend.enums.MotivoPulo;
import br.com.menthoros.backend.dto.output.TreinoRealizadoOutputDto;
import br.com.menthoros.backend.services.AtletaProgressService;
import br.com.menthoros.backend.services.AtletaPuloRetroativoService;
import br.com.menthoros.backend.services.AtletaTreinoFeedbackService;
import br.com.menthoros.backend.services.AtletaTreinoHojeService;
import br.com.menthoros.backend.services.AtletaWorkoutAnalysisService;
import br.com.menthoros.backend.dto.output.AthleteWorkoutAnalysisOutputDto;
import br.com.menthoros.backend.dto.output.GpsTraceOutputDto;
import br.com.menthoros.backend.dto.output.MelhoresEsforcosOutputDto;
import br.com.menthoros.backend.services.AtletaGpsTraceService;
import br.com.menthoros.backend.services.MelhorEsforcoService;
import br.com.menthoros.backend.services.TreinoService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@Validated
@RequestMapping("/api/v1/atletas")
@Tag(name = "atleta-treinos", description = "Registro e consulta de treinos pelo próprio atleta")
public class AtletaTreinoController {

    private final TreinoService treinoService;
    private final AtletaProgressService atletaProgressService;
    private final AtletaTreinoHojeService treinoHojeService;
    private final AtletaTreinoFeedbackService treinoFeedbackService;
    private final AtletaWorkoutAnalysisService atletaWorkoutAnalysisService;
    private final MelhorEsforcoService melhorEsforcoService;
    private final AtletaGpsTraceService atletaGpsTraceService;
    private final AtletaPuloRetroativoService puloRetroativoService;

    // @RequireTenant não se aplica: endpoints /me/ resolvem o atletaId do JWT via resolverAtletaIdAtual(),
    // sem receber um resource-ID como parâmetro. Isolamento garantido por TenantContext + queries tenant-scoped.

    @PostMapping("/me/treinos")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Registrar treino realizado manualmente")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Treino registrado com sucesso",
                    content = @Content(schema = @Schema(implementation = TreinoRealizadoOutputDto.class))),
            @ApiResponse(responseCode = "400", description = "Dados de entrada inválidos"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "422", description = "Regra de negócio violada (ex: data anterior a 7 dias)")
    })
    public ResponseEntity<TreinoRealizadoOutputDto> registrarTreinoManual(
            @Valid @RequestBody TreinoManualInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        TreinoRealizadoOutputDto output = treinoService.registrarTreinoManualAtleta(atletaId, input);
        return ResponseEntity.status(HttpStatus.CREATED).body(output);
    }

    @GetMapping("/me/treinos/hoje")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Treino planejado de hoje com alvos resolvidos (modo treino)",
            description = "'Hoje' é no fuso do atleta. Cada etapa traz o alvo efetivo (FC vence pace) "
                    + "resolvido pela mesma cadeia do push ao intervals.icu.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Treino de hoje",
                    content = @Content(schema = @Schema(implementation = TreinoHojeDto.class))),
            @ApiResponse(responseCode = "204", description = "Sem treino planejado hoje"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado")
    })
    public ResponseEntity<TreinoHojeDto> getTreinoHoje() {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return treinoHojeService.getTreinoHoje(atletaId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/me/treinos/hoje/pular")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Pular o treino de hoje (\"Não vou conseguir hoje\")",
            description = "Marca o planejado de hoje como PERDIDO com motivo opcional e carimbo. "
                    + "Não cria treino realizado; um registro posterior que vincule o planejado reverte o pulo.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Treino de hoje marcado como pulado",
                    content = @Content(schema = @Schema(implementation = TreinoHojeDto.class))),
            @ApiResponse(responseCode = "400", description = "Motivo fora da lista"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado"),
            @ApiResponse(responseCode = "422", description = "Sem treino planejado hoje, ou já realizado")
    })
    public ResponseEntity<TreinoHojeDto> pularTreinoHoje(
            @RequestBody(required = false) PularTreinoInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        MotivoPulo motivo = input != null ? input.motivo() : null;
        return ResponseEntity.ok(treinoHojeService.pularHoje(atletaId, motivo));
    }

    // Sem @RequireTenant: o atleta vem do token e a busca do treino filtra por atleta e tenant.
    @PostMapping("/me/treinos/{treinoPlanejadoId}/pular")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Declarar o pulo de um treino da semana, inclusive de dia passado",
            description = "PENDENTE vai a PERDIDO; PERDIDO recebe só o carimbo e o motivo. Aceito até o fim do "
                    + "semanaFim do plano, no fuso do atleta. Repetir troca o motivo e mantém o primeiro carimbo. "
                    + "O plano não muda de status.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Pulo declarado",
                    content = @Content(schema = @Schema(implementation = TreinoPlanejadoOutputDto.class))),
            @ApiResponse(responseCode = "400", description = "Motivo fora da lista"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta não encontrado, ou treino inexistente, de outro atleta, de plano não visível ou congelado"),
            @ApiResponse(responseCode = "409", description = "Escrita concorrente no mesmo treino; repetir"),
            @ApiResponse(responseCode = "422", description = "Treino futuro, semana já fechada, ou treino realizado ou parcial")
    })
    public ResponseEntity<TreinoPlanejadoOutputDto> pularTreino(
            @PathVariable UUID treinoPlanejadoId,
            @RequestBody(required = false) PularTreinoInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        MotivoPulo motivo = input != null ? input.motivo() : null;
        return ResponseEntity.ok(puloRetroativoService.pular(atletaId, treinoPlanejadoId, motivo));
    }

    @PostMapping("/me/treinos/hoje/concluir")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Concluir o treino de hoje (\"Concluí o treino\")",
            description = "Fecha o planejado de hoje em REALIZADO com treino realizado vinculado (duração e "
                    + "distância prescritas). Repetir a chamada devolve o mesmo estado e o mesmo treinoRealizadoId.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Treino de hoje concluído",
                    content = @Content(schema = @Schema(implementation = TreinoHojeDto.class))),
            @ApiResponse(responseCode = "400", description = "Requisição malformada"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado"),
            @ApiResponse(responseCode = "409", description = "Escrita concorrente no mesmo treino"),
            @ApiResponse(responseCode = "422", description = "Sem treino planejado hoje, pulado, parcial ou já realizado")
    })
    public ResponseEntity<TreinoHojeDto> concluirTreinoHoje() {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(treinoHojeService.concluirHoje(atletaId));
    }

    @PostMapping("/me/treinos/hoje/parcial")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Declarar o treino de hoje como parcial",
            description = "Grava PARCIAL e a fração (etapas concluídas ÷ etapas, ou duração feita ÷ prescrita) no "
                    + "planejado de hoje, sem criar treino realizado. Sem etapas e sem duração prescrita, o corpo "
                    + "pode vir vazio e a fração fica nula. Repetir com a mesma fração é idempotente.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Parcial declarado",
                    content = @Content(schema = @Schema(implementation = TreinoHojeDto.class))),
            @ApiResponse(responseCode = "400", description = "etapasConcluidas ou duracaoFeitaMin negativos"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado"),
            @ApiResponse(responseCode = "409", description = "Escrita concorrente no mesmo treino"),
            @ApiResponse(responseCode = "422", description = "Sem treino hoje, estado que não aceita parcial, campo ausente ou fração fora de (0, 1)")
    })
    public ResponseEntity<TreinoHojeDto> declararParcialHoje(
            @Valid @RequestBody(required = false) ExecucaoParcialInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(treinoHojeService.declararParcialHoje(atletaId, input));
    }

    @PostMapping("/me/treinos/hoje/partial-proposal/confirm")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Confirmar a proposta de execução parcial", description = "Grava PARCIAL e a fração da proposta no planejado de hoje, sem criar treino realizado.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Treino de hoje atualizado",
                    content = @Content(schema = @Schema(implementation = TreinoHojeDto.class))),
            @ApiResponse(responseCode = "400", description = "Campo obrigatório ausente"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado"),
            @ApiResponse(responseCode = "409", description = "O treino de hoje ou a proposta mudou"),
            @ApiResponse(responseCode = "422", description = "Sem treino hoje ou estado que não aceita a ação")
    })
    public ResponseEntity<TreinoHojeDto> confirmPartialProposal(@Valid @RequestBody PartialProposalConfirmInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(treinoHojeService.confirmPartialProposal(atletaId, input));
    }

    @PostMapping("/me/treinos/hoje/partial-proposal/dismiss")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Recusar a proposta de execução parcial", description = "A proposta do planejado não volta; status e atividade não mudam.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Treino de hoje atualizado",
                    content = @Content(schema = @Schema(implementation = TreinoHojeDto.class))),
            @ApiResponse(responseCode = "400", description = "Campo obrigatório ausente"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado"),
            @ApiResponse(responseCode = "409", description = "O treino de hoje ou a proposta mudou"),
            @ApiResponse(responseCode = "422", description = "Sem treino hoje ou estado que não aceita a ação")
    })
    public ResponseEntity<TreinoHojeDto> dismissPartialProposal(@Valid @RequestBody PartialProposalInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(treinoHojeService.dismissPartialProposal(atletaId, input.plannedWorkoutId()));
    }

    @PostMapping("/me/treinos/hoje/partial-proposal/shown")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Registrar a primeira exibição da proposta", description = "Só a primeira exibição é gravada.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Treino de hoje atualizado",
                    content = @Content(schema = @Schema(implementation = TreinoHojeDto.class))),
            @ApiResponse(responseCode = "400", description = "Campo obrigatório ausente"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Atleta do usuário autenticado não encontrado"),
            @ApiResponse(responseCode = "409", description = "O treino de hoje ou a proposta mudou"),
            @ApiResponse(responseCode = "422", description = "Sem treino hoje ou estado que não aceita a ação")
    })
    public ResponseEntity<TreinoHojeDto> markPartialProposalShown(@Valid @RequestBody PartialProposalInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(treinoHojeService.markPartialProposalShown(atletaId, input.plannedWorkoutId()));
    }

    @PostMapping("/me/realizados/{id}/feedback")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "\"Como foi?\" — feedback pós-treino (RPE, sensações, comentário)",
            description = "RPE é obrigatório (mesmo campo já usado pelo TSS e pelo readiness); sensações e "
                    + "comentário são opcionais. Um segundo envio substitui tudo — completude é o carimbo.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Feedback registrado",
                    content = @Content(schema = @Schema(implementation = TreinoRealizadoOutputDto.class))),
            @ApiResponse(responseCode = "400", description = "percepcaoEsforco ausente ou fora de 1–10"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Realizado inexistente, de outro atleta ou de outro tenant")
    })
    public ResponseEntity<TreinoRealizadoOutputDto> registrarFeedback(
            @PathVariable UUID id, @Valid @RequestBody FeedbackTreinoInputDto input) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(treinoFeedbackService.registrarFeedback(atletaId, id, input));
    }

    @GetMapping("/me/realizados/{id}/analise")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Análise pós-treino em linguagem de atleta",
            description = "Devolve o bloco do atleta da análise por IA. 200 PENDING vale por elegibilidade "
                    + "(RPE presente e treino dentro da janela de análise), mesmo antes de o processamento "
                    + "assíncrono criar a linha — logo após o registro. Nunca expõe os campos técnicos do coach.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Análise pronta (COMPLETED) ou em andamento (PENDING)",
                    content = @Content(schema = @Schema(implementation = AthleteWorkoutAnalysisOutputDto.class))),
            @ApiResponse(responseCode = "204", description = "Sem análise para mostrar — treino não elegível, análise falhou, bloco indisponível ou recurso desligado"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Realizado inexistente, de outro atleta ou de outro tenant")
    })
    public ResponseEntity<AthleteWorkoutAnalysisOutputDto> buscarAnaliseDoRealizado(@PathVariable UUID id) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return atletaWorkoutAnalysisService.buscarAnalise(atletaId, id)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @GetMapping("/me/realizados/{id}/trajeto")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Trajeto GPS simplificado de um treino realizado do atleta",
            description = "Polyline codificada (Google, precisão 5) com tempo relativo e FC por ponto, para os "
                    + "cards de compartilhamento. Dado de dispositivo Garmin: o cliente deve exibir a atribuição "
                    + "'Garmin [deviceName]'. Use 'temTrajeto' na listagem para saber se vale chamar.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Trajeto do treino",
                    content = @Content(schema = @Schema(implementation = GpsTraceOutputDto.class))),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "404", description = "Realizado inexistente, de outro atleta, de outro tenant ou sem trajeto GPS")
    })
    public ResponseEntity<GpsTraceOutputDto> buscarTrajetoDoRealizado(@PathVariable UUID id) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(atletaGpsTraceService.buscarTrajeto(atletaId, id));
    }

    @GetMapping("/me/treinos")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Listar treinos recentes do atleta autenticado")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Lista de treinos realizados no período",
                    content = @Content(array = @ArraySchema(schema = @Schema(implementation = TreinoRealizadoOutputDto.class)))),
            @ApiResponse(responseCode = "400", description = "Parâmetro dias fora do intervalo permitido [1, 30]"),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint")
    })
    public ResponseEntity<List<TreinoRealizadoOutputDto>> listarTreinosRecentes(
            @Parameter(description = "Número de dias a consultar (1–30, default 7)")
            @RequestParam(defaultValue = "7") @Min(1) @Max(TreinoService.MAX_JANELA_DIAS) Integer dias) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(treinoService.listarTreinosRecentes(atletaId, dias));
    }

    @GetMapping("/me/melhores-esforcos")
    @PreAuthorize("hasAnyRole('ATLETA','ADMIN')")
    @Operation(summary = "Melhores esforços do atleta autenticado, por distância (400m-10k)",
            description = "Lido do intervals.icu (pace-curves). 'integracaoConectada=false' não é erro — "
                    + "é o estado 'sem intervals.icu conectado ainda'.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Melhores esforços (ou vazio, se sem integração/dado)",
                    content = @Content(schema = @Schema(implementation = MelhoresEsforcosOutputDto.class))),
            @ApiResponse(responseCode = "401", description = "Token ausente ou inválido"),
            @ApiResponse(responseCode = "403", description = "Acesso negado — apenas atletas podem usar este endpoint"),
            @ApiResponse(responseCode = "409", description = "Indisponível para o canal Garmin (sem curve de pace)"),
            @ApiResponse(responseCode = "502", description = "Falha ao consultar o intervals.icu")
    })
    public ResponseEntity<MelhoresEsforcosOutputDto> getMelhoresEsforcos(
            @Parameter(description = "Janela: 42d, 1y ou all")
            @RequestParam(defaultValue = "42d")
            @Pattern(regexp = "42d|1y|all", message = "janela deve ser 42d, 1y ou all") String janela) {
        UUID atletaId = atletaProgressService.resolverAtletaIdAtual();
        return ResponseEntity.ok(melhorEsforcoService.buscarParaAtleta(atletaId, janela));
    }
}
