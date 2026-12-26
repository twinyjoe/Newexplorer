// Turns lambdas into plain classes. Android has no LambdaMetafactory.metafactory, and dx leaves that to others.
plugins {
    java
}

java {
    sourceCompatibility = JavaVersion.VERSION_1_8
    targetCompatibility = JavaVersion.VERSION_1_8
}

dependencies {
    implementation(libs.asm.commons)
    testImplementation(libs.junit)
}
