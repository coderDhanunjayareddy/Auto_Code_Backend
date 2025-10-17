package com.CodeReviewApp.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import com.CodeReviewApp.security.JwtFilter;

@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Autowired
    private JwtFilter jwtFilter;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
            // 1. Disable CSRF - Essential for stateless APIs
        .cors(Customizer.withDefaults())    
        .csrf(csrf -> csrf.disable())

            // 2. Define authorization rules - UPDATED WITH HEALTH ENDPOINTS
            .authorizeHttpRequests(requests -> requests
                .requestMatchers("/").permitAll()                    // Allow root for health checks
                .requestMatchers("/health").permitAll()              // Custom health endpoint
                .requestMatchers("/actuator/health").permitAll()     // Spring Boot Actuator health
                .requestMatchers("/actuator/info").permitAll()       // Spring Boot Actuator info
                .requestMatchers("/error").permitAll()               // Allow error pages
                .requestMatchers("/api/auth/**").permitAll()         // Authentication endpoints
                .requestMatchers("/api/submissions/**").hasAuthority("ROLE_DEVELOPER")
                .requestMatchers("/api/review/**").hasAuthority("ROLE_TESTER")
                .requestMatchers("/api/users/**").hasAuthority("ROLE_ADMIN")
                .anyRequest().authenticated()
            )

            // 3. Set session management to stateless - Crucial for JWT
            .sessionManagement(management -> management
                .sessionCreationPolicy(SessionCreationPolicy.STATELESS)
            );

        // 4. Add your custom JWT filter in the correct order
        http.addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);

        // 5. Build the filter chain
        
        return http.build();
    }

    @Bean
    public AuthenticationManager authenticationManager(
            AuthenticationConfiguration configuration) throws Exception {
        return configuration.getAuthenticationManager();
    }
}