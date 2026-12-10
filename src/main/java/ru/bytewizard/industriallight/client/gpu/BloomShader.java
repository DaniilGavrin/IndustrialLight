package ru.bytewizard.industriallight.client.gpu;

final class BloomShader {
    private BloomShader(){}
    static final String FRAGMENT="""
        #version 150
        uniform sampler2D glow;
        out vec4 result;
        void main(){
            vec2 size=vec2(textureSize(glow,0)),uv=gl_FragCoord.xy/size;
            vec2 stepSize=vec2(2.0)/size;
            vec3 sum=texture(glow,uv).rgb*.20;
            sum+=(texture(glow,uv+vec2(stepSize.x,0)).rgb+texture(glow,uv-vec2(stepSize.x,0)).rgb+
                  texture(glow,uv+vec2(0,stepSize.y)).rgb+texture(glow,uv-vec2(0,stepSize.y)).rgb)*.12;
            sum+=(texture(glow,uv+stepSize).rgb+texture(glow,uv-stepSize).rgb+
                  texture(glow,uv+vec2(stepSize.x,-stepSize.y)).rgb+texture(glow,uv+vec2(-stepSize.x,stepSize.y)).rgb)*.08;
            result=vec4(sum,1);
        }
        """;
}
