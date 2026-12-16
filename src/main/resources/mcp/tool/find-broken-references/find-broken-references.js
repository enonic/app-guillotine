/* global __ */

const tools = __.newBean('com.enonic.app.guillotine.mcp.McpToolsBean');

exports.execute = function (args, context) {
    return JSON.parse(tools.run('find-broken-references', JSON.stringify(args || {})));
};
