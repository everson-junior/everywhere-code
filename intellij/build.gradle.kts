import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "1.9.24"
    id("org.jetbrains.intellij") version "1.17.4"
}

group = "com.deepseek.everywhere"
version = project.findProperty("pluginVersion") as String? ?: "1.4.0"

repositories {
    mavenCentral()
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

// IntelliJ 2024.1 roda no JBR 17: gera bytecode 17 com qualquer JDK >= 17 (sem exigir toolchain 17 instalado).
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

tasks.withType<KotlinCompile>().configureEach {
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs = freeCompilerArgs + "-Xjdk-release=17"
    }
}

intellij {
    version.set("2024.1.2")
    type.set("IC")
    plugins.set(listOf())
    // Sem formulários .form nem código Java: a instrumentação não é necessária e falha com JDKs
    // cuja estrutura de pastas o gradle-intellij-plugin 1.x não reconhece ("Packages does not exist").
    instrumentCode.set(false)
}

tasks {
    patchPluginXml {
        sinceBuild.set("241")
        untilBuild.set(provider { null })
        changeNotes.set("""
            <b>1.4.0</b>
            <ul>
              <li><b>Live Coding</b>: arquivos do projeto alterados fora do editor (agente DSH, scripts, git) são abertos e revelados com animação de digitação, sem roubar o foco.</li>
              <li><b>Pasta do projeto como Workspace do DSH</b>: a página do DSH recebe a pasta do projeto (<code>dsh-ide-folder</code>) e o plugin <code>@local/dsh-ide-sync</code> registra o Workspace e abre a última conversa.</li>
              <li>Ações em Tools &gt; Connect EveryWhere: Ligar/Desligar Live Coding, Pular animação, Recarregar estado; item na barra de status.</li>
              <li>Configurações do Live Coding em Settings &gt; Tools &gt; Connect EveryWhere.</li>
            </ul>
            Versões anteriores:
            <ul>
              <li>Tool Window com navegador JCEF embutido</li>
              <li>Vínculo com a pasta do projeto aberto</li>
              <li>Gerenciamento do processo com recuperação automática em conflito de porta (exit code 1)</li>
              <li>Barra de ferramentas: Iniciar, Parar, Reiniciar, Recarregar, Navegador, Configurações</li>
            </ul>
        """.trimIndent())
    }

    test {
        useJUnit()
    }

    runPluginVerifier {
        ideVersions.set(listOf("IC-2024.1.2"))
    }

    publishPlugin {
        token.set(System.getenv("INTELLIJ_MARKETPLACE_TOKEN"))
    }

    buildSearchableOptions {
        enabled = false
    }
}
