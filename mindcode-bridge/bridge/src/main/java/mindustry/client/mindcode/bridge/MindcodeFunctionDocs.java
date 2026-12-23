package mindustry.client.mindcode.bridge;

import io.github.cardillan.mindcode.compiler.functions.BaseFunctionMapper;
import io.github.cardillan.mindcode.compiler.functions.FunctionMapper.FunctionSample;
import io.github.cardillan.mindcode.compiler.generation.variables.StandardNameCreator;
import io.github.cardillan.mindcode.logic.instructions.InstructionProcessor;
import io.github.cardillan.mindcode.logic.instructions.InstructionProcessorFactory;
import io.github.cardillan.mindcode.logic.opcodes.TypedArgument;
import io.github.cardillan.mindcode.profile.options.Target;
import mindustry.client.mindcode.spi.MindcodeModels.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Documentation for the built-in Mindcode functions of a target: readable signatures, a summary and a description
 * of every parameter.
 * <p>
 * Structure comes from the compiler itself ({@link BaseFunctionMapper#generateSamples()} and the typed arguments of
 * each sample instruction, which also provide the valid keyword values); summaries fall back to the hint Mindustry
 * itself shows for the instruction. Function specific summaries, parameter renames and descriptions are curated in
 * {@link #CURATED}, since the raw mlog parameter names ({@code attr1}, {@code ipt}, {@code what}) say little.
 */
final class MindcodeFunctionDocs{
    /**
     * {@code name | summary | param[>displayName]=description; ...}. Parameters are keyed by the compiler's name;
     * the optional {@code >displayName} renames it for display only (calls remain positional).
     */
    private static final String CURATED = """
        idle|Stop moving, but keep mining and building.|
        stop|Stop moving, mining and building.|
        move|Move the bound unit towards a position.|x=X coordinate to move to;y=Y coordinate to move to
        approach|Move the bound unit towards a position, stopping once within the given radius.|radius=Distance from the position at which to stop
        autoPathfind|Pathfind towards the enemy core or wave destination, like the default wave AI.|
        pathfind|Pathfind to a position over ground, avoiding obstacles.|x=X coordinate to move to;y=Y coordinate to move to
        boost|Enable or disable boosting (hovering) for units that can boost.|enable=1 to boost, 0 to land
        target|Aim at a position, optionally shooting.|shoot=1 to shoot, 0 to only aim
        targetp|Aim at a unit or building, leading moving targets.|unit=Unit or building to aim at;shoot=1 to shoot, 0 to only aim
        itemDrop|Drop the carried items into a building.|to=Building to drop into;amount=Number of items to drop
        itemTake|Take items from a building.|from=Building to take from;item=Item to take;amount=Number of items to take
        payDrop|Drop the carried payload.|
        payTake|Pick up the payload in front of the unit.|takeUnits=1 to also pick up units, 0 for blocks only
        payEnter|Enter the payload block (such as a reconstructor or core) the unit is over.|
        mine|Mine the ore at a tile.|x=X coordinate of the ore tile;y=Y coordinate of the ore tile
        flag|Set the flag of the bound unit; other processors can find it with getflag.|value=Flag number
        build|Place a block at a tile (the unit builds it).|x=X coordinate;y=Y coordinate;block=Block to build, e.g. @conveyor;rotation=Block rotation, 0 (right) to 3 (down);config=Block configuration, or null
        deconstruct|Deconstruct the block at a tile.|x=X coordinate;y=Y coordinate
        getBlock|Get the block type, building and floor at a tile.|x=X coordinate;y=Y coordinate;type=Receives the block type;floor=Receives the floor type
        within|Check whether the bound unit is within a radius of a position; returns 1 or 0.|x=X coordinate;y=Y coordinate;radius=Radius to check
        unbind|Release the bound unit and return it to its default AI.|
        ubind|Bind to the next unit of a type and store it in @unit.|type=Unit type to bind, e.g. @flare
        radar|Locate units around a building, within the range of that building.|attr1>filter1=First filter a unit must satisfy;attr2>filter2=Second filter a unit must satisfy;attr3>filter3=Third filter a unit must satisfy;sort=Property to rank the matching units by;order=1 for ascending, 0 for descending;turret=Building to scan around
        uradar|Locate units around the bound unit, within its range.|attr1>filter1=First filter a unit must satisfy;attr2>filter2=Second filter a unit must satisfy;attr3>filter3=Third filter a unit must satisfy;sort=Property to rank the matching units by;order=1 for ascending, 0 for descending
        ulocate|Locate a building, ore, spawn or enemy anywhere on the map using the bound unit.|oreType=Ore item to look for, when locating ore;outx>outX=Receives the X coordinate;outy>outY=Receives the Y coordinate;found=Receives 1 if something was found
        sensor|Read a property of a building or unit.|property=Property to read, e.g. @health or @copper
        getlink|Get the building linked to the processor at an index.|linkNum>index=Link index, starting at 0
        setrate|Set the processor speed in instructions per tick.|ipt>instructionsPerTick=Instructions per tick, limited by the processor's maximum
        print|Add text or a value to the print buffer. Nothing is shown until printflush.|what>value=Text or value to print
        printchar|Add a character to the print buffer by its character code.|value=Character code
        format|Replace the next unused {0}-{9} placeholder in the print buffer with a value.|value=Value to insert
        printflush|Display the print buffer on a message block and clear it.|message1>message=Message block to display on
        drawflush|Send the drawing buffer to a display and clear it.|display1>display=Display block to draw on
        clear|Fill the whole drawing buffer with a colour.|r=Red, 0-255;g=Green, 0-255;b=Blue, 0-255
        color|Set the draw colour.|r=Red, 0-255;g=Green, 0-255;b=Blue, 0-255;a=Alpha (opacity), 0-255
        col|Set the draw colour from a packed colour value (see packcolor).|packedColor=Packed colour, e.g. from packcolor
        stroke|Set the line width used for lines and outlines.|width=Line width in pixels
        line|Draw a line.|x=Start X;y=Start Y;x2=End X;y2=End Y
        rect|Draw a filled rectangle.|x=Left X;y=Bottom Y;width=Width in pixels;height=Height in pixels
        lineRect|Draw a rectangle outline.|x=Left X;y=Bottom Y;width=Width in pixels;height=Height in pixels
        poly|Draw a filled regular polygon.|x=Centre X;y=Centre Y;sides=Number of sides;radius=Radius in pixels;rotation=Rotation in degrees
        linePoly|Draw a regular polygon outline.|x=Centre X;y=Centre Y;sides=Number of sides;radius=Radius in pixels;rotation=Rotation in degrees
        triangle|Draw a filled triangle.|x=First corner X;y=First corner Y;x2=Second corner X;y2=Second corner Y;x3=Third corner X;y3=Third corner Y
        image|Draw the icon of an item, block, liquid or unit.|x=Centre X;y=Centre Y;image=What to draw, e.g. @copper;size=Size in pixels;rotation=Rotation in degrees
        drawPrint|Draw the print buffer as text on the display.|x=X position;y=Y position;align=Text alignment, e.g. :center
        packcolor|Pack red, green, blue and alpha components (each 0-1) into a single colour number.|r=Red, 0-1;g=Green, 0-1;b=Blue, 0-1;a=Alpha (opacity), 0-1
        unpackcolor|Split a packed colour into red, green, blue and alpha components (each 0-1).|value=Packed colour
        abs|Absolute value.|a=Number
        sign|Sign of a number: -1, 0 or 1.|a=Number
        floor|Round down to the nearest integer.|a=Number
        ceil|Round up to the nearest integer.|a=Number
        round|Round to the nearest integer.|a=Number
        sqrt|Square root.|a=Number
        log|Natural logarithm.|a=Number
        log10|Base 10 logarithm.|a=Number
        logn|Logarithm of a number in a given base.|a=Number;b=Base
        sin|Sine of an angle given in degrees.|a>degrees=Angle in degrees
        cos|Cosine of an angle given in degrees.|a>degrees=Angle in degrees
        tan|Tangent of an angle given in degrees.|a>degrees=Angle in degrees
        asin|Arc sine; the result is in degrees.|a>value=Number between -1 and 1
        acos|Arc cosine; the result is in degrees.|a>value=Number between -1 and 1
        atan|Arc tangent; the result is in degrees.|a>value=Number
        min|The smaller of two numbers.|a=First number;b=Second number
        max|The larger of two numbers.|a=First number;b=Second number
        rand|Random number from 0 up to (but not including) the argument.|a>limit=Upper bound
        noise|Simplex noise at a position.|a>x=X coordinate;b>y=Y coordinate
        len|Length of the vector (x, y).|a>x=Vector X;b>y=Vector Y
        angle|Angle of the vector (x, y) in degrees.|a>x=Vector X;b>y=Vector Y
        angleDiff|Smallest difference between two angles, in degrees.|a>first=First angle in degrees;b>second=Second angle in degrees
        write|Write a number to a linked memory cell, or to a variable in another processor.|value=Number to write;name>address=Cell address (or variable name) to write to
        wait|Pause the processor for a number of seconds.|value>seconds=Seconds to wait
        """;

    /** Parameter meanings that do not depend on the function. */
    private static final Map<String, String> GENERIC = Map.ofEntries(
        Map.entry("x", "X coordinate"),
        Map.entry("y", "Y coordinate"),
        Map.entry("x2", "Second X coordinate"),
        Map.entry("y2", "Second Y coordinate"),
        Map.entry("radius", "Radius"),
        Map.entry("width", "Width"),
        Map.entry("height", "Height"),
        Map.entry("rotation", "Rotation"),
        Map.entry("size", "Size"),
        Map.entry("duration", "Duration"),
        Map.entry("team", "Team"),
        Map.entry("amount", "Amount")
    );

    private static final int MAX_OPTIONS = 10;

    private record Curated(String summary, Map<String, String> renames, Map<String, String> descriptions){
    }

    private static final Map<String, Curated> CURATED_BY_NAME = parseCurated();
    private static final Map<String, Map<String, List<CompletionItem>>> CACHE = new ConcurrentHashMap<>();

    private MindcodeFunctionDocs(){
    }

    /** All documented built-in function signatures of the target, grouped by function name. */
    static Map<String, List<CompletionItem>> forTarget(Target target){
        return CACHE.computeIfAbsent(target.toString(), k -> build(target));
    }

    private static Map<String, List<CompletionItem>> build(Target target){
        InstructionProcessor ip = InstructionProcessorFactory.getInstructionProcessor(
            target.version(), target.type(), new StandardNameCreator());
        BaseFunctionMapper mapper = new BaseFunctionMapper(msg -> {}, ip, null);

        Map<String, List<CompletionItem>> result = new LinkedHashMap<>();
        Set<String> seenCalls = new HashSet<>();
        for(FunctionSample sample : mapper.generateSamples()){
            if(!seenCalls.add(sample.functionCall())) continue;
            result.computeIfAbsent(sample.name(), k -> new ArrayList<>()).add(describe(ip, target, sample));
        }
        return result;
    }

    private static CompletionItem describe(InstructionProcessor ip, Target target, FunctionSample sample){
        String name = sample.name();
        Curated curated = CURATED_BY_NAME.get(name);

        // 'result = obj.name(a, out b)': split the call into its result and arguments
        String call = sample.functionCall();
        int open = call.indexOf('(');
        int close = call.lastIndexOf(')');
        if(open < 0 || close < open){
            // not a plain call (e.g. a deprecated alias): show it as it is
            String note = sample.note().replace('\'', '`');
            return new CompletionItem(name, name, CompletionKind.FUNCTION, "", note.isEmpty() ? call : note, call, List.of());
        }
        String head = call.substring(0, open);
        String result = head.contains("=") ? head.substring(0, head.indexOf('=')).trim() : "";
        List<String> rawArgs = new ArrayList<>();
        for(String a : call.substring(open + 1, close).split(",")){
            if(!a.isBlank()) rawArgs.add(a.trim());
        }

        // Keyword/selector options come from the typed arguments of the sample instruction
        Map<String, String> options = new HashMap<>();
        sample.instruction().getTypedArguments().forEach(arg -> options.putAll(optionsOf(ip, arg)));

        List<ParamInfo> params = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        for(String raw : rawArgs){
            boolean out = raw.startsWith("out ");
            String bare = (out ? raw.substring(4) : raw);
            boolean keyword = bare.startsWith(":");
            if(keyword) bare = bare.substring(1);

            String display = curated != null ? curated.renames.getOrDefault(bare, bare) : bare;
            String description = curated != null ? curated.descriptions.get(bare) : null;
            if(description == null) description = GENERIC.getOrDefault(bare, "");
            String opts = options.get(bare);
            if(opts != null) description = description.isEmpty() ? opts : description + ". " + opts;

            params.add(new ParamInfo(display, description, out));
            shown.add((out ? "out " : "") + (keyword ? ":" : "") + display);
        }

        String prefix = head.substring(head.indexOf('=') + 1).trim(); // 'obj.name' or 'name'
        String signature = (result.isEmpty() ? "" : result + " = ") + prefix + "(" + String.join(", ", shown) + ")";

        String summary = curated != null ? curated.summary : "";
        if(summary.isEmpty()) summary = hint(ip, sample);
        if(summary.isEmpty()) summary = sample.note().replace('\'', '`');

        String detail = "(" + String.join(", ", shown) + ")";
        return new CompletionItem(name, name + "(", CompletionKind.FUNCTION, detail, summary, signature, List.copyOf(params));
    }

    private static Map<String, String> optionsOf(InstructionProcessor ip, TypedArgument arg){
        Collection<String> values = arg.type().getVersionKeywords(ip.getProcessorVersion());
        if(values.isEmpty() || arg.type().isSelector()) return Map.of();
        List<String> sorted = values.stream().sorted().toList();
        String shown = String.join(arg.type().isKeyword() ? ", :" : ", ", sorted.subList(0, Math.min(sorted.size(), MAX_OPTIONS)));
        if(sorted.size() > MAX_OPTIONS) shown += ", ... (" + (sorted.size() - MAX_OPTIONS) + " more)";
        String text = arg.type().isKeyword() ? "One of :" + shown : "For example " + shown;
        return Map.of(arg.argument().toMlog(), text);
    }

    private static String hint(InstructionProcessor ip, FunctionSample sample){
        return ip.getMetadata().getLogicStatementByOpcode(sample.instruction().getOpcode().getOpcode())
            .map(s -> s.hint().replace("[accent]", "").replace("[]", "").replace('\n', ' ').trim())
            .orElse("");
    }

    private static Map<String, Curated> parseCurated(){
        Map<String, Curated> map = new HashMap<>();
        for(String line : CURATED.split("\n")){
            line = line.strip();
            if(line.isEmpty()) continue;
            String[] parts = line.split("\\|", -1);
            Map<String, String> renames = new HashMap<>();
            Map<String, String> descriptions = new HashMap<>();
            if(parts.length > 2){
                for(String p : parts[2].split(";")){
                    int eq = p.indexOf('=');
                    if(eq < 0) continue;
                    String key = p.substring(0, eq).trim();
                    int gt = key.indexOf('>');
                    if(gt >= 0){
                        renames.put(key.substring(0, gt), key.substring(gt + 1));
                        key = key.substring(0, gt);
                    }
                    descriptions.put(key, p.substring(eq + 1).trim());
                }
            }
            map.put(parts[0].trim(), new Curated(parts[1].trim(), renames, descriptions));
        }
        return map;
    }
}
