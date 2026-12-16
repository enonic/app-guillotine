package com.enonic.app.guillotine.mcp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.enonic.app.guillotine.GuillotineConfigService;
import com.enonic.app.guillotine.mcp.shape.McpResult;
import com.enonic.app.guillotine.mcp.shape.ToolError;
import com.enonic.xp.context.ContextBuilder;
import com.enonic.xp.security.IdProviderKey;
import com.enonic.xp.security.PrincipalKey;
import com.enonic.xp.security.User;
import com.enonic.xp.security.auth.AuthenticationInfo;

import static com.enonic.app.guillotine.mcp.McpResults.structured;
import static com.enonic.app.guillotine.mcp.McpResults.text;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class McpToolsTest
{
    private static final AuthenticationInfo EDITOR = AuthenticationInfo.create()
        .user( User.create().key( PrincipalKey.ofUser( IdProviderKey.system(), "editor" ) ).login( "editor" ).build() )
        .build();

    private static final String ANONYMOUS_REFUSAL = "This tool needs a signed-in caller, and this call is anonymous. Do not retry; " +
        "ask the user to connect the MCP client to Enonic XP with sign-in.";

    private GuillotineConfigService configService;

    private final List<Map<String, Object>> calls = new ArrayList<>();

    private McpTools tools;

    @BeforeEach
    public void setUp()
    {
        configService = mock( GuillotineConfigService.class );
        when( configService.isMcpEnabled() ).thenReturn( true );
        tools = new McpTools( configService, List.of( new EchoTool( "echo" ), new EchoTool( "scan" ), new FailingTool() ) );
    }

    @Test
    public void testRejectsDuplicateToolNames()
    {
        assertThrows( IllegalArgumentException.class,
                      () -> new McpTools( configService, List.of( new EchoTool( "echo" ), new EchoTool( "echo" ) ) ) );
    }

    @Test
    public void testDispatchesByNameWithParsedArgs()
    {
        final Map<String, Object> result = asEditor( () -> tools.run( "echo", "{\"query\":\"news\",\"limit\":2}" ) );

        assertEquals( Map.of( "name", "echo", "args", Map.of( "query", "news", "limit", 2 ) ), structured( result ) );
        assertEquals( 1, calls.size() );
    }

    @Test
    public void testUnknownToolIsAnErrorWithoutCallingAnything()
    {
        assertEquals( "Unknown Guillotine MCP tool: drop.", errorText( asEditor( () -> tools.run( "drop", "{}" ) ) ) );
        assertTrue( calls.isEmpty() );
    }

    @Test
    public void testDisabledByConfigBeforeAnythingElse()
    {
        when( configService.isMcpEnabled() ).thenReturn( false );

        final String expected = "Guillotine MCP tools are disabled by configuration. Do not retry; ask the administrator to set " +
            "mcp.enabled=true in com.enonic.app.guillotine.cfg.";
        assertEquals( expected, errorText( tools.run( "echo", "{}" ) ) );
        assertEquals( expected, errorText( tools.run( "drop", "{}" ) ) );
        assertTrue( calls.isEmpty() );
    }

    @Test
    public void testAnonymousCallerIsRefusedForEveryTool()
    {
        for ( final String name : tools.names() )
        {
            assertEquals( ANONYMOUS_REFUSAL, errorText( tools.run( name, "{}" ) ) );
        }
        assertTrue( calls.isEmpty() );
        assertEquals( "scan", structured( asEditor( () -> tools.run( "scan", "{}" ) ) ).get( "name" ) );
    }

    @Test
    public void testArgsThatAreNotAJsonObjectAreAnError()
    {
        assertEquals( "Invalid arguments for echo: expected a JSON object.",
                      errorText( asEditor( () -> tools.run( "echo", "[1,2]" ) ) ) );
        assertEquals( "Invalid arguments for echo: expected a JSON object.",
                      errorText( asEditor( () -> tools.run( "echo", "{not json" ) ) ) );
        assertEquals( "Invalid arguments for echo: expected a JSON object.",
                      errorText( asEditor( () -> tools.run( "echo", "null" ) ) ) );
        assertTrue( calls.isEmpty() );
    }

    @Test
    public void testToolErrorBecomesItsMessageAndHint()
    {
        final Map<String, Object> result = asEditor( () -> tools.run( "fail", "{\"kind\":\"tool\"}" ) );

        assertEquals( "Bad type. Call describe-type.", errorText( result ) );
        assertFalse( result.containsKey( "structuredContent" ) );
    }

    @Test
    public void testUnexpectedExceptionHidesItsTextAndClass()
    {
        final String error = errorText( asEditor( () -> tools.run( "fail", "{\"kind\":\"bug\"}" ) ) );

        assertTrue( error.matches( "Internal error in fail \\(error id [0-9a-f]{8}\\)\\. Retry with narrower arguments, or ask the " +
                                       "administrator to look up the error id in the server log\\." ), error );
        assertFalse( error.contains( "secret" ) || error.contains( "IllegalStateException" ), error );
    }

    @Test
    public void testRealRegistryListsNamesInRegistrationOrder()
    {
        final McpTools real = new McpTools( mock( com.enonic.app.guillotine.ServiceFacade.class ),
                                            mock( com.enonic.app.guillotine.graphql.SchemaProvider.class ), configService );

        assertEquals( List.of( "list-projects", "describe-type", "query", "find-unreferenced", "find-broken-references" ), real.names() );
    }

    private static String errorText( final Map<String, Object> result )
    {
        assertEquals( true, result.get( "isError" ), result::toString );
        return text( result );
    }

    private static <T> T asEditor( final Callable<T> callable )
    {
        return ContextBuilder.create().authInfo( EDITOR ).build().callWith( callable );
    }

    private final class EchoTool
        implements McpTool
    {
        private final String name;

        EchoTool( final String name )
        {
            this.name = name;
        }

        @Override
        public String name()
        {
            return name;
        }

        @Override
        public Map<String, Object> execute( final Map<String, Object> args )
        {
            calls.add( args );
            return McpResult.success( Map.of( "name", name, "args", args ) );
        }
    }

    private static final class FailingTool
        implements McpTool
    {
        @Override
        public String name()
        {
            return "fail";
        }

        @Override
        public Map<String, Object> execute( final Map<String, Object> args )
        {
            if ( "tool".equals( args.get( "kind" ) ) )
            {
                throw new ToolError( "Bad type.", "Call describe-type." );
            }
            throw new IllegalStateException( "secret internal detail" );
        }
    }
}
