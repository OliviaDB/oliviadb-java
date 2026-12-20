      * SPDX-License-Identifier: Apache-2.0
      * A DL/I batch program for opensource COBOL 4J: GU, GN with a
      * parent, ISRT and REPL on BANKDB through CALL 'CBLTDLI'.
       IDENTIFICATION DIVISION.
       PROGRAM-ID. DLIDEMO.
       DATA DIVISION.
       WORKING-STORAGE SECTION.
       01  GU-FUNC             PIC X(4) VALUE 'GU  '.
       01  GN-FUNC             PIC X(4) VALUE 'GN  '.
       01  GHU-FUNC            PIC X(4) VALUE 'GHU '.
       01  ISRT-FUNC           PIC X(4) VALUE 'ISRT'.
       01  REPL-FUNC           PIC X(4) VALUE 'REPL'.
       01  SSA-C2              PIC X(26)
                               VALUE 'CUST    (CUSTNO  = C00002)'.
       01  SSA-C9              PIC X(26)
                               VALUE 'CUST    (CUSTNO  = C00009)'.
       01  SSA-CUST            PIC X(9)  VALUE 'CUST     '.
       01  IO-AREA.
           05  IO-CUSTNO       PIC X(6).
           05  IO-CNAME        PIC X(10).
           05  FILLER          PIC X(4).
       LINKAGE SECTION.
       01  IO-PCB              PIC X(100).
       01  DB-PCB.
           05  DBD-NAME        PIC X(8).
           05  SEG-LEVEL       PIC X(2).
           05  STATUS-CODE     PIC X(2).
       PROCEDURE DIVISION USING IO-PCB DB-PCB.
       MAIN.
           CALL 'CBLTDLI' USING GU-FUNC DB-PCB IO-AREA SSA-C2.
           DISPLAY 'GU C00002 STATUS=[' STATUS-CODE '] ' IO-CNAME.
           CALL 'CBLTDLI' USING GU-FUNC DB-PCB IO-AREA SSA-C9.
           DISPLAY 'GU C00009 STATUS=[' STATUS-CODE ']'.
           MOVE 'C00009NINE      ' TO IO-AREA.
           CALL 'CBLTDLI' USING ISRT-FUNC DB-PCB IO-AREA SSA-CUST.
           DISPLAY 'ISRT C00009 STATUS=[' STATUS-CODE ']'.
           CALL 'CBLTDLI' USING GHU-FUNC DB-PCB IO-AREA SSA-C2.
           MOVE 'BRAVO-NEW ' TO IO-CNAME.
           CALL 'CBLTDLI' USING REPL-FUNC DB-PCB IO-AREA.
           DISPLAY 'REPL C00002 STATUS=[' STATUS-CODE ']'.
           CALL 'CBLTDLI' USING GU-FUNC DB-PCB IO-AREA SSA-CUST.
           PERFORM UNTIL STATUS-CODE NOT = SPACES
              DISPLAY 'GN ' IO-CUSTNO ' ' IO-CNAME
              CALL 'CBLTDLI' USING GN-FUNC DB-PCB IO-AREA
              IF STATUS-CODE NOT = SPACES
                 DISPLAY 'END STATUS=[' STATUS-CODE ']'
              END-IF
           END-PERFORM.
           GOBACK.
