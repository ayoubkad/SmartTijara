package com.smarttijara.auth;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;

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
    void registrationIssuesHttpOnlyCookieWithoutExposingJwtInJson() throws Exception {
        UUID sellerId = UUID.randomUUID();
        when(authService.register(any())).thenReturn(new AuthDTOs.RegisterResponse(
                "registration-test-token", sellerId, "Test Seller", null,
                AuthDTOs.WhatsAppProvisioningStatus.PENDING_ONBOARDING, "Continue onboarding"));

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"seller@example.com","name":"Test Seller","password":"password123"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.token").doesNotExist())
                .andExpect(jsonPath("$.sellerId").value(sellerId.toString()))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("HttpOnly")))
                .andExpect(header().string("Set-Cookie", org.hamcrest.Matchers.containsString("Secure")));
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
}
