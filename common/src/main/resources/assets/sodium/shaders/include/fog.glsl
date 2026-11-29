float linear_fog_value(float vertexDistance, float fogStart, float fogEnd) {
    if (vertexDistance <= fogStart) {
        return 0.0;
    } else if (vertexDistance >= fogEnd) {
        return 1.0;
    }

    return (vertexDistance - fogStart) / (fogEnd - fogStart);
}

vec2 getFragDistance(vec3 position) {
#ifdef USE_SPHERICAL_FOG
    return vec2(length(position), length(position));
#else
    return vec2(max(length(position.xz), abs(position.y)), length(position));
#endif
}