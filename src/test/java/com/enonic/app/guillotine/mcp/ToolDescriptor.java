package com.enonic.app.guillotine.mcp;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

public final class ToolDescriptor
{
    private static final SchemaRegistry SCHEMAS = SchemaRegistry.withDefaultDialect( SpecificationVersion.DRAFT_2020_12 );

    private static final ObjectMapper JSON = new ObjectMapper();

    private ToolDescriptor()
    {
    }

    public static Map<String, Object> descriptor( final String name )
    {
        try (InputStream in = ToolDescriptor.class.getResourceAsStream( resource( name ) + ".yaml" ))
        {
            if ( in == null )
            {
                throw new IllegalArgumentException( "No descriptor for tool " + name );
            }
            return new YAMLMapper().readValue( in, new TypeReference<>()
            {
            } );
        }
        catch ( IOException e )
        {
            throw new UncheckedIOException( e );
        }
    }

    /**
     * What is wrong with {@code schema} as a JSON Schema (draft 2020-12, the dialect XP's MCP SDK validates with); empty when valid.
     */
    public static List<String> schemaErrors( final Object schema )
    {
        final Schema metaSchema = SCHEMAS.getSchema( SchemaLocation.of( "https://json-schema.org/draft/2020-12/schema" ) );
        return metaSchema.validate( JSON.valueToTree( schema ) ).stream().map( Error::toString ).toList();
    }

    /**
     * What is wrong with {@code value} as a structured result of {@code toolName}; empty when it matches the declared output schema.
     */
    public static List<String> outputSchemaErrors( final String toolName, final Object value )
    {
        final Object schema = descriptor( toolName ).get( "outputSchema" );
        if ( schema == null )
        {
            throw new IllegalArgumentException( toolName + " declares no outputSchema" );
        }
        return SCHEMAS.getSchema( JSON.valueToTree( schema ) ).validate( JSON.valueToTree( value ) ).stream().map( Error::toString ).toList();
    }

    static String controller( final String name )
    {
        return resource( name ) + ".js";
    }

    private static String resource( final String name )
    {
        return "/mcp/tool/" + name + "/" + name;
    }
}
