package br.com.menthoros.backend.controller;

import br.com.menthoros.backend.dto.output.AnaliseWorkoutOutputDto;
import br.com.menthoros.backend.enums.AnaliseStatus;
import br.com.menthoros.backend.enums.PrimaryAnalysisCause;
import br.com.menthoros.backend.exception.DomainNotFoundException;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.services.AnaliseWorkoutService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AnaliseWorkoutControllerTest {

    @Mock
    private AnaliseWorkoutService analiseWorkoutService;

    @InjectMocks
    private AnaliseWorkoutController controller;

    private UUID treinoId;
    private UUID tenantId;
    private AnaliseWorkoutOutputDto analiseDto;

    @BeforeEach
    void setUp() {
        treinoId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);

        analiseDto = new AnaliseWorkoutOutputDto(
                UUID.randomUUID(),
                treinoId,
                AnaliseStatus.COMPLETED,
                "Execução dentro do esperado",
                "Análise técnica detalhada do treino",
                PrimaryAnalysisCause.NORMAL,
                "Continue o plano atual",
                List.of("GOOD_EXECUTION"),
                8,
                "RPE delta 0 indica execução precisa",
                Instant.now()
        , null, null, null, null, null, null, null);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void returns_200_with_completed_analysis() {
        when(analiseWorkoutService.buscarAnalise(treinoId, tenantId))
                .thenReturn(Optional.of(analiseDto));

        ResponseEntity<AnaliseWorkoutOutputDto> response = controller.getAnalise(treinoId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().status()).isEqualTo(AnaliseStatus.COMPLETED);
        assertThat(response.getBody().executionScore()).isEqualTo(8);
    }

    @Test
    void returns_204_when_analysis_is_pending_or_absent() {
        when(analiseWorkoutService.buscarAnalise(treinoId, tenantId))
                .thenReturn(Optional.empty());

        ResponseEntity<AnaliseWorkoutOutputDto> response = controller.getAnalise(treinoId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(response.getBody()).isNull();
    }

    @Test
    void propagates_not_found_when_treino_belongs_to_other_tenant() {
        when(analiseWorkoutService.buscarAnalise(treinoId, tenantId))
                .thenThrow(new DomainNotFoundException("Treino não encontrado"));

        assertThatThrownBy(() -> controller.getAnalise(treinoId))
                .isInstanceOf(DomainNotFoundException.class)
                .hasMessageContaining("Treino não encontrado");
    }

    @Test
    void delegates_tenant_resolution_to_tenant_context() {
        UUID differentTenant = UUID.randomUUID();
        TenantContext.setTenantId(differentTenant);

        when(analiseWorkoutService.buscarAnalise(treinoId, differentTenant))
                .thenReturn(Optional.of(analiseDto));

        ResponseEntity<AnaliseWorkoutOutputDto> response = controller.getAnalise(treinoId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    // ===== fix-analysis-block-reason, 2.3, 2.4, 2.8 =====

    private String json(AnaliseWorkoutOutputDto dto) throws Exception {
        return new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValueAsString(dto);
    }

    @Test
    void bloqueada_pelo_classificador_traz_desfecho_motivo_e_sinal_sem_texto_do_bloco() throws Exception {
        AnaliseWorkoutOutputDto retida = new AnaliseWorkoutOutputDto(UUID.randomUUID(), treinoId, AnaliseStatus.COMPLETED,
                "s", null, null, null, null, 7, null, Instant.now(), null, null, null, null,
                br.com.menthoros.backend.enums.AtletaDesfecho.BLOQUEADO, "PRESCRICAO_CLASSIFICADOR", true);
        when(analiseWorkoutService.buscarAnalise(treinoId, tenantId)).thenReturn(Optional.of(retida));

        String corpo = json(controller.getAnalise(treinoId).getBody());

        assertThat(corpo).contains("\"atletaDesfecho\":\"BLOQUEADO\"")
                .contains("\"atletaBloqueadoMotivo\":\"PRESCRICAO_CLASSIFICADOR\"")
                .contains("\"atletaMensagemRetida\":true")
                .doesNotContain("atletaComoFoi");
    }

    @Test
    void analise_anterior_sem_desfecho_nao_ganha_campos_novos() throws Exception {
        when(analiseWorkoutService.buscarAnalise(treinoId, tenantId)).thenReturn(Optional.of(analiseDto));

        assertThat(json(controller.getAnalise(treinoId).getBody()))
                .doesNotContain("atletaDesfecho").doesNotContain("atletaMensagemRetida");
    }

    @Test
    void fora_da_janela_responde_200_com_o_desfecho() throws Exception {
        AnaliseWorkoutOutputDto fora = new AnaliseWorkoutOutputDto(null, treinoId, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                br.com.menthoros.backend.enums.AtletaDesfecho.FORA_DA_JANELA, null, null);
        when(analiseWorkoutService.buscarAnalise(treinoId, tenantId)).thenReturn(Optional.of(fora));

        ResponseEntity<AnaliseWorkoutOutputDto> response = controller.getAnalise(treinoId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(json(response.getBody())).contains("FORA_DA_JANELA").doesNotContain("\"status\"");
    }
}
