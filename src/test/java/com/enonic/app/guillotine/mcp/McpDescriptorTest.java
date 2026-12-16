package com.enonic.app.guillotine.mcp;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.enonic.app.guillotine.GuillotineConfigService;
import com.enonic.app.guillotine.ServiceFacade;
import com.enonic.app.guillotine.graphql.SchemaProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

public class McpDescriptorTest
{
    private static final Map<String, Object> ANNOTATIONS =
        Map.of( "readOnlyHint", true, "destructiveHint", false, "idempotentHint", true, "openWorldHint", false );

    private static final Set<String> ALWAYS_LOADED = Set.of( "list-projects", "query" );

    private final List<String> names =
        new McpTools( mock( ServiceFacade.class ), mock( SchemaProvider.class ), mock( GuillotineConfigService.class ) ).names();


    @Test
    public void testEachRegisteredToolHasExactlyOneDescriptorAndController()
        throws Exception
    {
        final Path root = Path.of( getClass().getResource( "/mcp/tool" ).toURI() ).getParent();
        final List<String> expected = names.stream()
            .flatMap( name -> List.of( "tool/" + name + "/" + name + ".yaml", "tool/" + name + "/" + name + ".js" ).stream() )
            .sorted().toList();
        try (var files = Files.walk( root ))
        {
            final List<String> actual = files.filter( Files::isRegularFile )
                .map( root::relativize )
                .map( path -> path.toString().replace( '\\', '/' ) )
                .filter( path -> !path.equals( "probe/stringify.js" ) )
                .sorted().toList();
            assertEquals( expected, actual );
        }

    }

    @Test
    public void testEveryDescriptorAllowsSignedInCallersAndEveryToolTakesReadContent()
    {
        for ( final String name : names )
        {
            final Map<String, Object> descriptor = ToolDescriptor.descriptor( name );
            assertEquals( "MCPTool", descriptor.get( "kind" ), name );
            assertFalse( descriptor.containsKey( "name" ), name );
            assertFalse( descriptor.containsKey( "tools" ), name );
            assertEquals( List.of( "role:system.authenticated" ), descriptor.get( "allow" ), name );
            assertEquals( "cms.read", descriptor.get( "scope" ), name );
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    public void testEveryToolIsAReadOnlyToolWithValidClosedSchemas()
    {
        for ( final String name : names )
        {
            final Map<String, Object> tool = ToolDescriptor.descriptor( name );
            assertTrue( name.matches( "[a-z]+(-[a-z]+)*" ), name );
            assertTrue( ( "com.enonic.app.guillotine__" + name ).length() <= 128, name );
            assertTrue( tool.get( "title" ) instanceof String title && !title.isBlank(), name );
            assertTrue( tool.get( "description" ) instanceof String description && !description.isBlank(), name );
            assertEquals( ANNOTATIONS, tool.get( "annotations" ), name );

            final Map<String, Object> input = (Map<String, Object>) tool.get( "inputSchema" );
            assertEquals( "object", input.get( "type" ), name );
            assertEquals( false, input.get( "additionalProperties" ), name );
            assertEquals( List.of(), ToolDescriptor.schemaErrors( input ), name );
            if ( tool.get( "outputSchema" ) != null )
            {
                assertEquals( List.of(), ToolDescriptor.schemaErrors( tool.get( "outputSchema" ) ), name );
            }
        }
    }

    @Test
    public void testSchemaCheckCatchesAnInvalidSchema()
    {
        assertFalse( ToolDescriptor.schemaErrors( Map.of( "type", "objekt" ) ).isEmpty() );
        assertFalse( ToolDescriptor.schemaErrors( Map.of( "type", "object", "required", "name" ) ).isEmpty() );
    }

    @Test
    public void testOnlyEntryToolsAreAlwaysLoaded()
    {
        for ( final String name : names )
        {
            final Map<String, Object> tool = ToolDescriptor.descriptor( name );
            final Object meta = tool.get( "_meta" );
            if ( ALWAYS_LOADED.contains( name ) )
            {
                assertEquals( Map.of( "anthropic/alwaysLoad", true ), meta, name );
            }
            else
            {
                assertNull( meta, name );
            }
        }
    }
}
