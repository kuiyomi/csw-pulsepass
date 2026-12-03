package br.pucrs.pulsepass.analytics.security;

import br.pucrs.pulsepass.security.RealmTokens;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class ServiceSecurity {
  @Bean
  SecurityFilterChain routes(HttpSecurity http) throws Exception {
    return http.csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers("/actuator/health", "/actuator/prometheus", "/error")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/telemetry")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .oauth2ResourceServer(
            r -> r.jwt(j -> j.jwtAuthenticationConverter(RealmTokens.converter())))
        .build();
  }
}
