package com.smarttijara.auth;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.smarttijara.exception.ApiProblemFactory;
import com.smarttijara.exception.EmailAlreadyExistsResponse;
import com.smarttijara.exception.GlobalExceptionHandler;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class AuthControllerRegisterTest {

    @Mock
    private AuthService authService;

    @Mock
    private SellerService sellerService;

    @Mock
    private ApiProblemFactory apiProblemFactory;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        AuthController authController = new AuthController(authService, sellerService);
        GlobalExceptionHandler exceptionHandler = new GlobalExceptionHandler(apiProblemFactory);
        mockMvc = MockMvcBuilders.standaloneSetup(authController)
                .setControllerAdvice(exceptionHandler)
                .build();
    }

    @Test
    @DisplayName("POST /api/auth/register returns 409 EMAIL_ALREADY_EXISTS payload")
    void registerReturns409WhenEmailAlreadyExists() throws Exception {
        when(authService.register(any())).thenThrow(
                new ResponseStatusException(HttpStatus.CONFLICT, EmailAlreadyExistsResponse.ERROR_CODE));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "email": "taken@example.com",
                                  "name": "Test",
                                  "password": "password123",
                                  "personalPhone": "+212600000000"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(EmailAlreadyExistsResponse.ERROR_CODE))
                .andExpect(jsonPath("$.redirect").value(EmailAlreadyExistsResponse.LOGIN_REDIRECT));

        verify(authService).register(any(AuthDTOs.RegisterRequest.class));
    }

    @Test
    @DisplayName("plain HTTP can opt out, and a secure request still forces Secure")
    void plainHttpOptOutOmitsSecureUntilTheRequestItselfIsSecure() throws Exception {
        AuthController controller = new AuthController(authService, sellerService);
        ReflectionTestUtils.setField(controller, "secureCookies", false);
        MockMvc http = MockMvcBuilders.standaloneSetup(controller).build();
        when(authService.login(any())).thenReturn(new AuthDTOs.AuthResponse(
                "jwt-token", UUID.randomUUID(), "Test Seller",
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING, "/auth/onboarding"));

        http.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"seller@example.com","password":"password123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("jwt=jwt-token")))
                .andExpect(header().string("Set-Cookie", not(containsString("Secure"))));
        http.perform(post("/api/auth/login").secure(true).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"seller@example.com","password":"password123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Set-Cookie", containsString("Secure")));
    }
}
