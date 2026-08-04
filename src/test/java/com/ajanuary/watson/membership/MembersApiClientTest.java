package com.ajanuary.watson.membership;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.ajanuary.watson.membership.MembersApiClient.MemberDetails;
import com.ajanuary.watson.portalapi.PortalApiClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

public class MembersApiClientTest {

  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

  private static MemberDetails detailsOf(MembersApiClient.MembershipStatus status) {
    var ref = new AtomicReference<MemberDetails>();
    status.map(ref::set, verificationUrl -> fail("expected a member, got a verification url"));
    return ref.get();
  }

  @Test
  void treatsMissingNameAsEmptyRatherThanThrowing() throws IOException, InterruptedException {
    var portalApiClient = mock(PortalApiClient.class);
    var responseData =
        OBJECT_MAPPER.readTree(
            """
            {
              "the-member": {
                "roles": ["some-role"]
              }
            }
            """);
    when(portalApiClient.send(any(), any())).thenReturn(responseData);

    var apiClient = new MembersApiClient(URI.create("https://example.com"), portalApiClient);

    var memberships = apiClient.getMemberStatus(List.of());

    var details = detailsOf(memberships.get("the-member"));
    assertEquals("", details.name(), "missing name should be treated as blank, not throw");
    assertEquals(List.of("some-role"), details.roles());
  }

  @Test
  void treatsMissingRolesAsEmptyRatherThanThrowing() throws IOException, InterruptedException {
    var portalApiClient = mock(PortalApiClient.class);
    var responseData =
        OBJECT_MAPPER.readTree(
            """
            {
              "the-member": {
                "name": "the-name"
              }
            }
            """);
    when(portalApiClient.send(any(), any())).thenReturn(responseData);

    var apiClient = new MembersApiClient(URI.create("https://example.com"), portalApiClient);

    var memberships = apiClient.getMemberStatus(List.of());

    var details = detailsOf(memberships.get("the-member"));
    assertEquals("the-name", details.name());
    assertTrue(details.roles().isEmpty(), "missing roles should be treated as an empty list");
  }

  @Test
  void readsNameAndRolesWhenPresent() throws IOException, InterruptedException {
    var portalApiClient = mock(PortalApiClient.class);
    var responseData =
        OBJECT_MAPPER.readTree(
            """
            {
              "the-member": {
                "name": "the-name",
                "roles": ["role-1", "role-2"]
              }
            }
            """);
    when(portalApiClient.send(any(), any())).thenReturn(responseData);

    var apiClient = new MembersApiClient(URI.create("https://example.com"), portalApiClient);

    var memberships = apiClient.getMemberStatus(List.of());

    var details = detailsOf(memberships.get("the-member"));
    assertEquals("the-name", details.name());
    assertEquals(List.of("role-1", "role-2"), details.roles());
  }
}
