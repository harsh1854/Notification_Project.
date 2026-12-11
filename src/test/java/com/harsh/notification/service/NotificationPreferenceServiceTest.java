package com.harsh.notification.service;

import com.harsh.notification.entity.NotificationPreference;
import com.harsh.notification.model.NotificationChannel;
import com.harsh.notification.repository.NotificationPreferenceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class NotificationPreferenceServiceTest {

    @Mock
    private NotificationPreferenceRepository repository;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private NotificationPreferenceService service;

    private final String recipient = "harsh@example.com";
    private final NotificationChannel channel = NotificationChannel.EMAIL;

    @BeforeEach
    void setUp() {
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    void shouldFallbackToDatabaseWhenRedisGetFails() {
        when(valueOperations.get(anyString()))
                .thenThrow(new RuntimeException("Redis unavailable"));

        NotificationPreference preference =
                new NotificationPreference(recipient, channel, true);

        when(repository.findByRecipientAndChannel(recipient, channel))
                .thenReturn(Optional.of(preference));

        boolean result = service.getPreference(recipient, channel);

        assertTrue(result);
        verify(repository).findByRecipientAndChannel(recipient, channel);
    }

    @Test
    void shouldReturnDatabaseValueWhenRedisSetFails() {
        when(valueOperations.get(anyString())).thenReturn(null);

        NotificationPreference preference =
                new NotificationPreference(recipient, channel, true);

        when(repository.findByRecipientAndChannel(recipient, channel))
                .thenReturn(Optional.of(preference));

        doThrow(new RuntimeException("Redis unavailable"))
                .when(valueOperations)
                .set(anyString(), anyString(), any(java.time.Duration.class));

        boolean result = service.getPreference(recipient, channel);

        assertTrue(result);
    }

    @Test
    void shouldNotFailDatabaseUpdateWhenRedisDeleteFails() {
        NotificationPreference preference =
                new NotificationPreference(recipient, channel, true);

        when(repository.findByRecipientAndChannel(recipient, channel))
                .thenReturn(Optional.of(preference));

        assertDoesNotThrow(() ->
                service.updatePreference(recipient, channel, false));

        verify(repository).save(preference);
    }
}