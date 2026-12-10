package br.com.menthoros.backend.services.impl;

import br.com.menthoros.backend.LogCapture;
import br.com.menthoros.backend.config.external.StravaProperties;
import br.com.menthoros.backend.dto.output.StravaSyncPauseStatusDto;
import br.com.menthoros.backend.dto.strava.StravaTokenResponse;
import br.com.menthoros.backend.entity.Assessoria;
import br.com.menthoros.backend.entity.Atleta;
import br.com.menthoros.backend.entity.IntegracaoExterna;
import br.com.menthoros.backend.enums.FonteDados;
import br.com.menthoros.backend.exception.ResourceNotFoundException;
import br.com.menthoros.backend.exception.handler.GlobalExceptionHandler;
import br.com.menthoros.backend.multitenancy.TenantContext;
import br.com.menthoros.backend.repository.AtletaRepository;
import br.com.menthoros.backend.repository.IntegracaoExternaRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class StravaOAuthServiceImplTest {

    @Mock
    private StravaProperties stravaProperties;
    @Mock
    private AtletaRepository atletaRepository;
    @Mock
    private IntegracaoExternaRepository integracaoExternaRepository;
    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private WebClient stravaWebClient;

    private StravaOAuthServiceImpl service;
    private UUID atletaId;
    private UUID tenantId;

    @BeforeEach
    void setUp() {
        service = new StravaOAuthServiceImpl(stravaProperties, atletaRepository, integracaoExternaRepository, stravaWebClient);
        atletaId = UUID.randomUUID();
        tenantId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Nested
    @DisplayName("exchangeCodeForToken — hook D5.2 (Strava nasce pausado quando intervals.icu já está ativo)")
    class ExchangeCodeForTokenHook {

        private Atleta atleta;

        @BeforeEach
        void setUpAtleta() {
            Assessoria assessoria = new Assessoria();
            assessoria.setId(tenantId);
            atleta = new Atleta();
            atleta.setId(atletaId);
            atleta.setAssessoria(assessoria);

            when(stravaProperties.getTokenUri()).thenReturn("https://www.strava.com/oauth/token");
            when(stravaWebClient.post().uri(anyString()).body(any()).retrieve()
                    .bodyToMono(StravaTokenResponse.class).block())
                    .thenReturn(new StravaTokenResponse("Bearer", null, 21600, "refresh-token", "access-token", null));
        }

        @Test
        @DisplayName("intervals.icu ativo: integração Strava nasce com autoSyncPausado=true no MESMO save")
        void nasceComAutoSyncPausadoTrue() {
            when(integracaoExternaRepository.findByAtletaIdAndPlataforma(atletaId, FonteDados.STRAVA))
                    .thenReturn(Optional.empty());
            when(integracaoExternaRepository.findActiveByAtletaIdAndPlataformaInAndTenantId(atletaId, List.of(FonteDados.INTERVALS_ICU, FonteDados.GARMIN), tenantId))
                    .thenReturn(List.of(new IntegracaoExterna()));
            when(integracaoExternaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            IntegracaoExterna resultado = service.exchangeCodeForToken("code-oauth", atleta);

            assertThat(resultado.isAutoSyncPausado()).isTrue();
            verify(integracaoExternaRepository, times(1)).save(any());
        }

        @Test
        @DisplayName("sem intervals.icu conectado: autoSyncPausado fica no default false, sem regressão")
        void semIntervalsIcuMantemDefaultFalse() {
            when(integracaoExternaRepository.findByAtletaIdAndPlataforma(atletaId, FonteDados.STRAVA))
                    .thenReturn(Optional.empty());
            when(integracaoExternaRepository.findActiveByAtletaIdAndPlataformaInAndTenantId(atletaId, List.of(FonteDados.INTERVALS_ICU, FonteDados.GARMIN), tenantId))
                    .thenReturn(List.of());
            when(integracaoExternaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            IntegracaoExterna resultado = service.exchangeCodeForToken("code-oauth", atleta);

            assertThat(resultado.isAutoSyncPausado()).isFalse();
        }

        @Test
        @DisplayName("reconexão com flag herdada true + intervals.icu já desconectado: permanece true, não reseta")
        void reconexaoPreservaFlagHerdadaSemIntervalsIcu() {
            IntegracaoExterna existente = new IntegracaoExterna();
            existente.setAutoSyncPausado(true);

            when(integracaoExternaRepository.findByAtletaIdAndPlataforma(atletaId, FonteDados.STRAVA))
                    .thenReturn(Optional.of(existente));
            when(integracaoExternaRepository.findActiveByAtletaIdAndPlataformaInAndTenantId(atletaId, List.of(FonteDados.INTERVALS_ICU, FonteDados.GARMIN), tenantId))
                    .thenReturn(List.of());
            when(integracaoExternaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            IntegracaoExterna resultado = service.exchangeCodeForToken("code-oauth", atleta);

            assertThat(resultado.isAutoSyncPausado()).isTrue();
        }

        @Test
        @DisplayName("reconexão com flag herdada true + intervals.icu ainda ativo: permanece true, idempotente")
        void reconexaoPreservaFlagHerdadaComIntervalsIcuAtivo() {
            IntegracaoExterna existente = new IntegracaoExterna();
            existente.setAutoSyncPausado(true);

            when(integracaoExternaRepository.findByAtletaIdAndPlataforma(atletaId, FonteDados.STRAVA))
                    .thenReturn(Optional.of(existente));
            when(integracaoExternaRepository.findActiveByAtletaIdAndPlataformaInAndTenantId(atletaId, List.of(FonteDados.INTERVALS_ICU, FonteDados.GARMIN), tenantId))
                    .thenReturn(List.of(new IntegracaoExterna()));
            when(integracaoExternaRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            IntegracaoExterna resultado = service.exchangeCodeForToken("code-oauth", atleta);

            assertThat(resultado.isAutoSyncPausado()).isTrue();
            verify(integracaoExternaRepository, times(1)).save(any());
        }
    }

    @Nested
    @DisplayName("pausarSync")
    class PausarSync {

        @Test
        @DisplayName("integração presente: seta autoSyncPausado=true e salva")
        void integracaoPresenteSetaTrue() {
            IntegracaoExterna integracao = integracaoStrava(false);
            when(integracaoExternaRepository.findByAtletaIdAndPlataformaAndTenantId(atletaId, FonteDados.STRAVA, tenantId))
                    .thenReturn(Optional.of(integracao));
            when(integracaoExternaRepository.save(any(IntegracaoExterna.class))).thenAnswer(inv -> inv.getArgument(0));

            StravaSyncPauseStatusDto resultado = service.pausarSync(atletaId, tenantId);

            assertThat(resultado.autoSyncPausado()).isTrue();
            assertThat(integracao.isAutoSyncPausado()).isTrue();
            verify(integracaoExternaRepository).save(integracao);
        }

        @Test
        @DisplayName("integração ausente: lança ResourceNotFoundException (404)")
        void integracaoAusenteLancaExcecao() {
            when(integracaoExternaRepository.findByAtletaIdAndPlataformaAndTenantId(atletaId, FonteDados.STRAVA, tenantId))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.pausarSync(atletaId, tenantId))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(integracaoExternaRepository, never()).save(any());
        }

        @Test
        @DisplayName("idempotente: chamar duas vezes com já pausado não lança erro")
        void idempotente() {
            IntegracaoExterna integracao = integracaoStrava(true);
            when(integracaoExternaRepository.findByAtletaIdAndPlataformaAndTenantId(atletaId, FonteDados.STRAVA, tenantId))
                    .thenReturn(Optional.of(integracao));
            when(integracaoExternaRepository.save(any(IntegracaoExterna.class))).thenAnswer(inv -> inv.getArgument(0));

            StravaSyncPauseStatusDto resultado = service.pausarSync(atletaId, tenantId);

            assertThat(resultado.autoSyncPausado()).isTrue();
        }
    }

    @Nested
    @DisplayName("retomarSync")
    class RetomarSync {

        @Test
        @DisplayName("integração presente: seta autoSyncPausado=false e salva")
        void integracaoPresenteSetaFalse() {
            IntegracaoExterna integracao = integracaoStrava(true);
            when(integracaoExternaRepository.findByAtletaIdAndPlataformaAndTenantId(atletaId, FonteDados.STRAVA, tenantId))
                    .thenReturn(Optional.of(integracao));
            when(integracaoExternaRepository.save(any(IntegracaoExterna.class))).thenAnswer(inv -> inv.getArgument(0));

            StravaSyncPauseStatusDto resultado = service.retomarSync(atletaId, tenantId);

            assertThat(resultado.autoSyncPausado()).isFalse();
            assertThat(integracao.isAutoSyncPausado()).isFalse();
        }

        @Test
        @DisplayName("integração ausente: lança ResourceNotFoundException (404)")
        void integracaoAusenteLancaExcecao() {
            when(integracaoExternaRepository.findByAtletaIdAndPlataformaAndTenantId(atletaId, FonteDados.STRAVA, tenantId))
                    .thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.retomarSync(atletaId, tenantId))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(integracaoExternaRepository, never()).save(any());
        }

        @Test
        @DisplayName("idempotente: chamar duas vezes com já retomado não lança erro")
        void idempotente() {
            IntegracaoExterna integracao = integracaoStrava(false);
            when(integracaoExternaRepository.findByAtletaIdAndPlataformaAndTenantId(atletaId, FonteDados.STRAVA, tenantId))
                    .thenReturn(Optional.of(integracao));
            when(integracaoExternaRepository.save(any(IntegracaoExterna.class))).thenAnswer(inv -> inv.getArgument(0));

            StravaSyncPauseStatusDto resultado = service.retomarSync(atletaId, tenantId);

            assertThat(resultado.autoSyncPausado()).isFalse();
        }
    }

    @Nested
    @DisplayName("falha do endpoint de token — corpo do provedor fora do log (fix-log-secret-exposure)")
    class FalhaDoEndpointDeToken {

        private static final String MARCADOR = "marcador-sintetico-do-corpo-5d8e";

        private LogCapture logs;

        @BeforeEach
        void setUpFalha() {
            logs = new LogCapture();
            when(stravaProperties.getTokenUri()).thenReturn("https://www.strava.com/oauth/token");
            when(stravaWebClient.post().uri(anyString()).body(any()).retrieve()
                    .bodyToMono(StravaTokenResponse.class).block())
                    .thenThrow(WebClientResponseException.create(400, "Bad Request", HttpHeaders.EMPTY,
                            ("{\"message\":\"" + MARCADOR + "\"}").getBytes(StandardCharsets.UTF_8),
                            StandardCharsets.UTF_8));
        }

        @AfterEach
        void tearDownFalha() {
            logs.close();
        }

        @Test
        @DisplayName("troca de code: nem o log nem a exceção carregam o corpo; ficam status e operação")
        void trocaDeCodeNaoExpoeOCorpo() {
            Atleta atleta = new Atleta();
            atleta.setId(atletaId);

            Throwable erro = catchThrowable(() -> service.exchangeCodeForToken("code-oauth", atleta));

            assertThat(erro).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("status=400")
                    .hasMessageContaining("operacao=authorization_code");
            assertThat(erro.getMessage()).doesNotContain(MARCADOR);
            assertThat(erro.getCause().getMessage()).doesNotContain(MARCADOR);
            assertThat(logs.linhas()).noneMatch(l -> l.contains(MARCADOR));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("status=400") && l.contains("operacao=authorization_code"));
            verify(integracaoExternaRepository, never()).save(any());
        }

        @Test
        @DisplayName("a exceção da troca de code atravessa o handler global sem corpo e sem rótulo de tenant")
        void excecaoAtravessaOHandlerSemCorpoNemRotuloDeTenant() {
            Atleta atleta = new Atleta();
            atleta.setId(atletaId);
            IllegalStateException erro = (IllegalStateException)
                    catchThrowable(() -> service.exchangeCodeForToken("code-oauth", atleta));

            var resposta = new GlobalExceptionHandler().handleIllegalState(erro);

            assertThat(logs.linhas()).noneMatch(l -> l.contains(MARCADOR));
            assertThat(logs.linhas()).noneMatch(l -> l.contains("Contexto de tenant"));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("GlobalExceptionHandler")
                    && l.contains("IllegalStateException") && l.contains("operacao=authorization_code"));
            assertThat(resposta.getStatusCode().value()).isEqualTo(403);
        }

        @Test
        @DisplayName("renovação: o log não carrega o corpo, registra a operação, e o efeito na integração é o de antes")
        void renovacaoNaoExpoeOCorpo() {
            IntegracaoExterna integracao = integracaoStrava(false);
            integracao.setAccessToken("access-antigo");
            integracao.setRefreshToken("refresh-antigo");
            integracao.setTokenExpiraEm(Instant.now().plusSeconds(60));
            when(integracaoExternaRepository.findActiveByAtletaIdAndPlataformaAndTenantId(atletaId, FonteDados.STRAVA, tenantId))
                    .thenReturn(Optional.of(integracao));

            assertThatThrownBy(() -> service.getValidToken(atletaId))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Token Strava expirado");

            assertThat(logs.linhas()).noneMatch(l -> l.contains(MARCADOR));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("status=400") && l.contains("operacao=refresh_token"));
            assertThat(logs.linhas()).anyMatch(l -> l.contains("Falha ao renovar token Strava para atleta " + atletaId));
            // Caracterização do efeito em memória; a persistência depende da transação do chamador.
            assertThat(integracao.isAtivo()).isFalse();
            assertThat(integracao.getAccessToken()).isNull();
            assertThat(integracao.getRefreshToken()).isNull();
            verify(integracaoExternaRepository).save(integracao);
        }
    }

    private IntegracaoExterna integracaoStrava(boolean autoSyncPausado) {
        IntegracaoExterna integracao = new IntegracaoExterna();
        integracao.setPlataforma(FonteDados.STRAVA);
        integracao.setAtivo(true);
        integracao.setAutoSyncPausado(autoSyncPausado);
        integracao.setAtualizadoEm(LocalDateTime.now());
        return integracao;
    }
}
